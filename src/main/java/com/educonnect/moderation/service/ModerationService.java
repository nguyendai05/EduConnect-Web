package com.educonnect.moderation.service;

import com.educonnect.admin.domain.AuditLog;
import com.educonnect.admin.dto.OfferingReviewForm;
import com.educonnect.admin.dto.TutorReviewForm;
import com.educonnect.admin.repository.AuditLogJpaRepository;
import com.educonnect.admin.service.OfferingReviewService;
import com.educonnect.admin.service.TutorReviewService;
import com.educonnect.common.exception.ServiceProblem;
import com.educonnect.job.dto.JobReviewRequest;
import com.educonnect.job.service.JobReviewService;
import com.educonnect.moderation.client.AiModerationClient;
import com.educonnect.moderation.config.ModerationProperties;
import com.educonnect.moderation.domain.ModerationTargetType;
import com.educonnect.moderation.domain.ModerationTriageGroup;
import com.educonnect.moderation.dto.BulkApproveResultDTO;
import com.educonnect.moderation.dto.ModerationBadgeDTO;
import com.educonnect.moderation.dto.ModerationQueueSummaryDTO;
import com.educonnect.moderation.repository.AiModerationRepository;
import com.educonnect.moderation.repository.AiModerationRepository.StoredResult;
import com.educonnect.security.AccountPrincipal;
import com.educonnect.user.UserAccount;
import com.educonnect.user.service.AccountGuard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * BS01: Điều phối phân tích AI PhoBERT hỗ trợ kiểm duyệt hai chiều (Học viên & Gia sư),
 * đối chiếu phiên bản nội dung (content_version == entity.version) và duyệt nhanh hàng loạt
 * có con người giám sát (human-in-the-loop).
 */
@Service
@Profile("db-dev")
public class ModerationService {
    private static final Logger log = LoggerFactory.getLogger(ModerationService.class);
    public static final int MAX_BULK_ITEMS = 50;

    private final AccountGuard guard;
    private final JdbcTemplate jdbc;
    private final AiModerationRepository repository;
    private final AiModerationClient client;
    private final ModerationProperties properties;
    private final JobReviewService jobReviewService;
    private final OfferingReviewService offeringReviewService;
    private final TutorReviewService tutorReviewService;
    private final AuditLogJpaRepository audits;
    private final TransactionTemplate requiresNewTx;

    public ModerationService(AccountGuard guard,
                             JdbcTemplate jdbc,
                             AiModerationRepository repository,
                             AiModerationClient client,
                             ModerationProperties properties,
                             JobReviewService jobReviewService,
                             OfferingReviewService offeringReviewService,
                             TutorReviewService tutorReviewService,
                             AuditLogJpaRepository audits,
                             PlatformTransactionManager txManager) {
        this.guard = guard;
        this.jdbc = jdbc;
        this.repository = repository;
        this.client = client;
        this.properties = properties;
        this.jobReviewService = jobReviewService;
        this.offeringReviewService = offeringReviewService;
        this.tutorReviewService = tutorReviewService;
        this.audits = audits;
        this.requiresNewTx = new TransactionTemplate(txManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public record ScanReport(int totalCandidates, int succeeded, int failed) {}

    public record QueueAiData(Map<Long, ModerationBadgeDTO> badges, ModerationQueueSummaryDTO summary) {}

    private record ContentSnapshot(
            ModerationTargetType targetType,
            Long targetId,
            Long learnerOrTutorId,
            Long version,
            String status,
            String title,
            String body,
            String extraText) {

        boolean isPendingReview() {
            return switch (targetType) {
                case JOB_POST, TUTOR_PROFILE -> "PENDING".equals(status);
                case OFFERING -> "IN_REVIEW".equals(status);
            };
        }
    }

    /** Nạp huy hiệu AI và thống kê 4 nhóm cho danh sách bản ghi trên trang hàng đợi. */
    public QueueAiData loadQueueBadges(AccountPrincipal principal,
                                       ModerationTargetType type,
                                       Collection<Long> ids,
                                       boolean pendingView) {
        guard.require(principal, "ADMIN");
        if (ids == null || ids.isEmpty()) {
            return new QueueAiData(Map.of(), new ModerationQueueSummaryDTO(
                    type, properties.isEnabled(), pendingView, 0, 0, 0, 0, 0, 0, null));
        }

        List<Long> orderedIds = ids.stream().filter(id -> id != null && id > 0).distinct().toList();
        Map<Long, ContentSnapshot> snapshots = loadSnapshots(type, orderedIds);
        Map<Long, StoredResult> storedMap;
        try {
            storedMap = repository.findByTargets(type, orderedIds);
        } catch (DataAccessException ex) {
            log.warn("Không đọc được bảng ai_moderation_results: {}", ex.getMessage());
            storedMap = Map.of();
        }

        Map<Long, ModerationBadgeDTO> badges = new LinkedHashMap<>();
        int safe = 0, review = 0, violation = 0, unanalyzed = 0, bulkEligible = 0;
        String activeModel = null;

        for (Long id : orderedIds) {
            ContentSnapshot snap = snapshots.get(id);
            ModerationBadgeDTO badge = toBadge(type, id, snap, storedMap.get(id));
            badges.put(id, badge);
            switch (badge.triageGroup()) {
                case SAFE_TO_APPROVE -> safe++;
                case NEEDS_REVIEW -> review++;
                case VIOLATION_SUSPECTED -> violation++;
                case UNANALYZED -> unanalyzed++;
            }
            if (badge.eligibleForBulkApprove()) {
                bulkEligible++;
            }
            if (activeModel == null && badge.versionFresh() && badge.modelVersion() != null) {
                activeModel = badge.modelVersion();
            }
        }

        ModerationQueueSummaryDTO summary = new ModerationQueueSummaryDTO(
                type,
                properties.isEnabled(),
                pendingView,
                orderedIds.size(),
                safe,
                review,
                violation,
                unanalyzed,
                bulkEligible,
                activeModel);
        return new QueueAiData(badges, summary);
    }

    /** Nạp kết quả AI cho trang chi tiết; nếu đang chờ duyệt và chưa có kết quả ở phiên bản hiện tại thì tự quét nhẹ. */
    public ModerationBadgeDTO loadDetailBadge(AccountPrincipal principal, ModerationTargetType type, Long targetId) {
        guard.require(principal, "ADMIN");
        Optional<ContentSnapshot> optSnap = loadSnapshot(type, targetId);
        if (optSnap.isEmpty()) {
            return ModerationBadgeDTO.unanalyzed(type, targetId, 0L, false, false);
        }
        ContentSnapshot snap = optSnap.get();
        Optional<StoredResult> optStored = safeFindStored(type, targetId);
        ModerationBadgeDTO current = toBadge(type, targetId, snap, optStored.orElse(null));

        if (!current.versionFresh()
                && snap.isPendingReview()
                && properties.isAutoAnalyzeDetail()
                && client.isAutoCallAllowed()) {
            return analyzeSnapshot(snap, false);
        }
        return current;
    }

    /** Quản trị viên bấm quét lại AI cho một bản ghi cụ thể. */
    public ModerationBadgeDTO recheckOne(AccountPrincipal principal, ModerationTargetType type, Long targetId) {
        guard.require(principal, "ADMIN");
        ContentSnapshot snap = loadSnapshot(type, targetId)
                .orElseThrow(() -> ServiceProblem.notFound("Không tìm thấy mục cần phân tích AI."));
        return analyzeSnapshot(snap, true);
    }

    /** Quản trị viên quét AI cho các mục đang chờ duyệt chưa có kết quả phân tích ở phiên bản mới nhất. */
    public ScanReport scanPendingQueue(AccountPrincipal principal, ModerationTargetType type) {
        guard.require(principal, "ADMIN");
        if (!properties.isEnabled()) {
            throw ServiceProblem.conflict("Chức năng kết nối AI đang được tắt trong cấu hình hệ thống.");
        }
        List<Long> candidateIds = findUnanalyzedPendingIds(type, properties.getScanLimit());
        int succeeded = 0;
        int failed = 0;
        for (Long id : candidateIds) {
            Optional<ContentSnapshot> snap = loadSnapshot(type, id);
            if (snap.isEmpty()) continue;
            ModerationBadgeDTO result = analyzeSnapshot(snap.get(), true);
            if (result.versionFresh()) {
                succeeded++;
            } else {
                failed++;
            }
        }
        return new ScanReport(candidateIds.size(), succeeded, failed);
    }

    /**
     * Duyệt nhanh các mục thuộc nhóm SAFE_TO_APPROVE đã được quản trị viên kiểm tra và tích chọn.
     * Bắt buộc kiểm tra lại: (1) quyền ADMIN, (2) kết quả AI là SAFE_TO_APPROVE và đúng phiên bản,
     * (3) các điều kiện nghiệp vụ của từng Service gốc (phiên bản thực thể, trạng thái chờ duyệt, tài khoản hoạt động, minh chứng).
     */
    public BulkApproveResultDTO bulkApprove(AccountPrincipal principal,
                                            ModerationTargetType type,
                                            List<String> itemTokens) {
        UserAccount admin = guard.require(principal, "ADMIN");
        if (type == null) {
            throw ServiceProblem.invalid("Thiếu loại hàng đợi cần duyệt.");
        }
        if (itemTokens == null || itemTokens.isEmpty()) {
            throw ServiceProblem.invalid("Hãy chọn ít nhất một mục ở nhóm 'Có thể duyệt' trước khi duyệt hàng loạt.");
        }

        Map<Long, Long> requested = parseItemTokens(itemTokens);
        if (requested.isEmpty()) {
            throw ServiceProblem.invalid("Danh sách mục được chọn không hợp lệ.");
        }
        if (requested.size() > MAX_BULK_ITEMS) {
            throw ServiceProblem.invalid("Mỗi lần chỉ duyệt hàng loạt tối đa " + MAX_BULK_ITEMS + " mục.");
        }

        Map<Long, StoredResult> storedMap = repository.findByTargets(type, requested.keySet());
        List<Long> approvedIds = new ArrayList<>();
        List<String> skippedReasons = new ArrayList<>();
        String modelVersionUsed = null;

        for (Map.Entry<Long, Long> entry : requested.entrySet()) {
            Long itemId = entry.getKey();
            Long expectedVersion = entry.getValue();
            StoredResult stored = storedMap.get(itemId);

            if (stored == null || !"ANALYZED".equals(stored.status())) {
                skippedReasons.add("#" + itemId + ": chưa có kết quả phân tích AI");
                continue;
            }
            if (!Objects.equals(stored.contentVersion(), expectedVersion)) {
                skippedReasons.add("#" + itemId + ": nội dung đã thay đổi sau lần quét AI");
                continue;
            }
            if (stored.triageGroup() != ModerationTriageGroup.SAFE_TO_APPROVE) {
                skippedReasons.add("#" + itemId + ": không thuộc nhóm 'Có thể duyệt'");
                continue;
            }

            try {
                requiresNewTx.executeWithoutResult(status -> approveSingleInTx(principal, type, itemId, expectedVersion));
                approvedIds.add(itemId);
                if (modelVersionUsed == null && stored.modelVersion() != null) {
                    modelVersionUsed = stored.modelVersion();
                }
            } catch (ServiceProblem problem) {
                skippedReasons.add("#" + itemId + ": " + problem.getMessage());
            } catch (RuntimeException ex) {
                log.warn("Bỏ qua mục {} ({}) khi duyệt hàng loạt: {}", itemId, type, ex.getMessage());
                skippedReasons.add("#" + itemId + ": trạng thái hoặc phiên bản vừa thay đổi");
            }
        }

        if (!approvedIds.isEmpty()) {
            final String finalModelVer = modelVersionUsed;
            final int skipped = skippedReasons.size();
            requiresNewTx.executeWithoutResult(status -> {
                AuditLog batchLog = AuditLog.create();
                batchLog.setActorUserId(admin.id());
                batchLog.setActionCode("AI_BULK_APPROVE");
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("targetType", type.name());
                meta.put("approvedIds", approvedIds);
                meta.put("approvedCount", approvedIds.size());
                meta.put("skippedCount", skipped);
                if (finalModelVer != null) {
                    meta.put("aiModelVersion", finalModelVer);
                }
                batchLog.setMetadata(meta);
                batchLog.setCreatedAt(Instant.now());
                audits.saveAndFlush(batchLog);
            });
        }

        return new BulkApproveResultDTO(
                requested.size(),
                approvedIds.size(),
                skippedReasons.size(),
                skippedReasons);
    }

    private void approveSingleInTx(AccountPrincipal principal,
                                   ModerationTargetType type,
                                   Long itemId,
                                   Long expectedVersion) {
        String note = "Duyệt nhanh với hỗ trợ sàng lọc AI (PhoBERT)";
        switch (type) {
            case JOB_POST -> {
                Optional<ContentSnapshot> snap = loadSnapshot(ModerationTargetType.JOB_POST, itemId);
                JobReviewRequest form = new JobReviewRequest();
                form.setAction("approve");
                form.setVersion(expectedVersion);
                form.setReason(note);
                jobReviewService.review(principal, itemId, form);
                snap.ifPresent(s -> notifyJobApproved(s.learnerOrTutorId(), itemId, s.title(), expectedVersion + 1));
            }
            case OFFERING -> {
                OfferingReviewForm form = new OfferingReviewForm();
                form.setAction("approve");
                form.setVersion(expectedVersion);
                form.setReason(note);
                offeringReviewService.decide(principal, itemId, form);
            }
            case TUTOR_PROFILE -> {
                TutorReviewForm form = new TutorReviewForm();
                form.setAction("approve");
                form.setVersion(expectedVersion);
                form.setReason(note);
                tutorReviewService.decide(principal, itemId, form);
            }
        }
    }

    private void notifyJobApproved(Long learnerId, Long jobId, String title, Long newVersion) {
        if (learnerId == null) return;
        String shortTitle = title == null ? ("#" + jobId) : (title.length() <= 120 ? title : title.substring(0, 119) + "…");
        jdbc.update("""
                INSERT IGNORE INTO notifications (recipient_user_id, event_key, notification_type, title, body, created_at)
                VALUES (?, ?, 'JOB_REVIEW', ?, ?, ?)
                """,
                learnerId,
                "job-review:" + jobId + ":" + newVersion,
                "Tin tìm gia sư đã được duyệt",
                "Tin \"" + shortTitle + "\" của bạn đã được duyệt và hiển thị công khai để gia sư ứng tuyển.",
                Timestamp.from(Instant.now()));
    }

    private ModerationBadgeDTO analyzeSnapshot(ContentSnapshot snap, boolean manualAction) {
        String hash = sha256Hex(snap.targetType().name() + "\n" + snap.title() + "\n" + snap.body() + "\n" + snap.extraText());
        AiModerationClient.Prediction pred = client.predict(
                snap.targetType(),
                snap.targetId(),
                snap.version(),
                snap.title(),
                snap.body(),
                snap.extraText(),
                manualAction);

        Instant now = Instant.now();
        Optional<ContentSnapshot> latest = loadSnapshot(snap.targetType(), snap.targetId());
        if (latest.isEmpty() || !Objects.equals(latest.get().version(), snap.version())) {
            return ModerationBadgeDTO.unanalyzed(
                    snap.targetType(),
                    snap.targetId(),
                    latest.map(ContentSnapshot::version).orElse(snap.version()),
                    latest.map(ContentSnapshot::isPendingReview).orElse(false),
                    true);
        }

        if (!pred.success()) {
            StoredResult failedRecord = new StoredResult(
                    null,
                    snap.targetType(),
                    snap.targetId(),
                    snap.version(),
                    hash,
                    "FAILED",
                    ModerationTriageGroup.UNANALYZED,
                    null,
                    null,
                    null,
                    null,
                    null,
                    pred.errorMessage(),
                    null,
                    null,
                    null,
                    now);
            safeUpsert(failedRecord);
            return ModerationBadgeDTO.unanalyzed(snap.targetType(), snap.targetId(), snap.version(), snap.isPendingReview(), false);
        }

        StoredResult stored = new StoredResult(
                null,
                snap.targetType(),
                snap.targetId(),
                snap.version(),
                hash,
                "ANALYZED",
                pred.triageGroup(),
                pred.predictedLabel(),
                pred.cleanProb(),
                pred.offensiveProb(),
                pred.policyProb(),
                pred.matchedRule(),
                pred.reason(),
                pred.suggestedRejectNote(),
                pred.modelVersion(),
                pred.latencyMs(),
                now);
        safeUpsert(stored);
        return toBadge(snap.targetType(), snap.targetId(), snap, stored);
    }

    private static ModerationBadgeDTO toBadge(ModerationTargetType type,
                                              Long id,
                                              ContentSnapshot snap,
                                              StoredResult stored) {
        long entityVer = snap == null ? 0L : snap.version();
        boolean pending = snap != null && snap.isPendingReview();
        if (stored == null) {
            return ModerationBadgeDTO.unanalyzed(type, id, entityVer, pending, false);
        }
        boolean versionMatches = Objects.equals(stored.contentVersion(), entityVer);
        if (!versionMatches) {
            return ModerationBadgeDTO.unanalyzed(type, id, entityVer, pending, true);
        }
        if (!"ANALYZED".equals(stored.status()) || stored.triageGroup() == ModerationTriageGroup.UNANALYZED) {
            return new ModerationBadgeDTO(
                    type,
                    id,
                    entityVer,
                    pending,
                    false,
                    false,
                    ModerationTriageGroup.UNANALYZED,
                    null,
                    null,
                    null,
                    null,
                    null,
                    stored.reason() != null ? stored.reason() : "Chưa phân tích được (dịch vụ AI tạm thời không phản hồi).",
                    null,
                    stored.modelVersion(),
                    stored.latencyMs(),
                    stored.analyzedAt());
        }
        return new ModerationBadgeDTO(
                type,
                id,
                entityVer,
                pending,
                true,
                false,
                stored.triageGroup(),
                stored.predictedLabel(),
                stored.cleanProb(),
                stored.offensiveProb(),
                stored.policyProb(),
                stored.matchedRule(),
                stored.reason(),
                stored.suggestedRejectNote(),
                stored.modelVersion(),
                stored.latencyMs(),
                stored.analyzedAt());
    }

    private Optional<StoredResult> safeFindStored(ModerationTargetType type, Long id) {
        try {
            return repository.findByTarget(type, id);
        } catch (DataAccessException ex) {
            log.warn("Không đọc được kết quả AI: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    private void safeUpsert(StoredResult record) {
        try {
            repository.upsert(record);
        } catch (DataAccessException ex) {
            log.warn("Không ghi được kết quả AI vào ai_moderation_results: {}", ex.getMessage());
        }
    }

    private Optional<ContentSnapshot> loadSnapshot(ModerationTargetType type, Long id) {
        if (id == null || id <= 0) return Optional.empty();
        Map<Long, ContentSnapshot> map = loadSnapshots(type, List.of(id));
        return Optional.ofNullable(map.get(id));
    }

    private Map<Long, ContentSnapshot> loadSnapshots(ModerationTargetType type, List<Long> ids) {
        if (ids == null || ids.isEmpty()) return Map.of();
        String placeholders = String.join(",", ids.stream().map(x -> "?").toList());
        Map<Long, ContentSnapshot> out = new LinkedHashMap<>();
        switch (type) {
            case JOB_POST -> jdbc.query("""
                    SELECT id, learner_id, version, status, title, description
                      FROM job_posts
                     WHERE id IN (""" + placeholders + ")",
                    rs -> {
                        long id = rs.getLong("id");
                        out.put(id, new ContentSnapshot(
                                ModerationTargetType.JOB_POST,
                                id,
                                rs.getLong("learner_id"),
                                rs.getLong("version"),
                                rs.getString("status"),
                                nullToEmpty(rs.getString("title")),
                                nullToEmpty(rs.getString("description")),
                                ""));
                    },
                    ids.toArray());
            case OFFERING -> jdbc.query("""
                    SELECT id, tutor_id, version, status, title, description, terms_text
                      FROM offerings
                     WHERE id IN (""" + placeholders + ")",
                    rs -> {
                        long id = rs.getLong("id");
                        out.put(id, new ContentSnapshot(
                                ModerationTargetType.OFFERING,
                                id,
                                rs.getLong("tutor_id"),
                                rs.getLong("version"),
                                rs.getString("status"),
                                nullToEmpty(rs.getString("title")),
                                nullToEmpty(rs.getString("description")),
                                nullToEmpty(rs.getString("terms_text"))));
                    },
                    ids.toArray());
            case TUTOR_PROFILE -> jdbc.query("""
                    SELECT tp.user_id, tp.version, tp.review_status, tp.headline, u.bio
                      FROM tutor_profiles tp
                      JOIN user_accounts u ON u.id = tp.user_id
                     WHERE tp.user_id IN (""" + placeholders + ")",
                    rs -> {
                        long id = rs.getLong("user_id");
                        out.put(id, new ContentSnapshot(
                                ModerationTargetType.TUTOR_PROFILE,
                                id,
                                id,
                                rs.getLong("version"),
                                rs.getString("review_status"),
                                nullToEmpty(rs.getString("headline")),
                                nullToEmpty(rs.getString("bio")),
                                ""));
                    },
                    ids.toArray());
        }
        return out;
    }

    private List<Long> findUnanalyzedPendingIds(ModerationTargetType type, int limit) {
        try {
            return switch (type) {
                case JOB_POST -> jdbc.queryForList("""
                        SELECT j.id
                          FROM job_posts j
                          LEFT JOIN ai_moderation_results m
                            ON m.target_type = 'JOB_POST' AND m.target_id = j.id
                         WHERE j.status = 'PENDING'
                           AND (m.id IS NULL OR m.status <> 'ANALYZED' OR m.content_version <> j.version)
                         ORDER BY j.created_at ASC, j.id ASC
                         LIMIT ?
                        """, Long.class, limit);
                case OFFERING -> jdbc.queryForList("""
                        SELECT o.id
                          FROM offerings o
                          LEFT JOIN ai_moderation_results m
                            ON m.target_type = 'OFFERING' AND m.target_id = o.id
                         WHERE o.status = 'IN_REVIEW'
                           AND (m.id IS NULL OR m.status <> 'ANALYZED' OR m.content_version <> o.version)
                         ORDER BY o.updated_at ASC, o.id ASC
                         LIMIT ?
                        """, Long.class, limit);
                case TUTOR_PROFILE -> jdbc.queryForList("""
                        SELECT t.user_id
                          FROM tutor_profiles t
                          LEFT JOIN ai_moderation_results m
                            ON m.target_type = 'TUTOR_PROFILE' AND m.target_id = t.user_id
                         WHERE t.review_status = 'PENDING'
                           AND (m.id IS NULL OR m.status <> 'ANALYZED' OR m.content_version <> t.version)
                         ORDER BY t.updated_at ASC, t.user_id ASC
                         LIMIT ?
                        """, Long.class, limit);
            };
        } catch (DataAccessException ex) {
            log.warn("Không truy vấn được danh sách chờ quét AI: {}", ex.getMessage());
            return List.of();
        }
    }

    private static Map<Long, Long> parseItemTokens(List<String> tokens) {
        Map<Long, Long> out = new LinkedHashMap<>();
        Set<String> unique = new LinkedHashSet<>(tokens);
        for (String raw : unique) {
            if (raw == null || raw.isBlank()) continue;
            String[] parts = raw.strip().split(":");
            if (parts.length != 2) continue;
            try {
                long id = Long.parseLong(parts[0].strip());
                long ver = Long.parseLong(parts[1].strip());
                if (id > 0 && ver >= 0) {
                    out.put(id, ver);
                }
            } catch (NumberFormatException ignored) {
                // bỏ qua token lỗi cú pháp
            }
        }
        return out;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
