package com.educonnect.report.service;

import com.educonnect.admin.domain.AuditLog;
import com.educonnect.admin.domain.Report;
import com.educonnect.admin.domain.ReportEvidence;
import com.educonnect.admin.domain.ReportEvidenceId;
import com.educonnect.admin.domain.ReportReason;
import com.educonnect.admin.domain.ReportStatus;
import com.educonnect.admin.repository.AuditLogJpaRepository;
import com.educonnect.admin.repository.ReportEvidenceJpaRepository;
import com.educonnect.admin.repository.ReportJpaRepository;
import com.educonnect.common.exception.ServiceProblem;
import com.educonnect.contract.domain.Contract;
import com.educonnect.contract.repository.ContractJpaRepository;
import com.educonnect.file.domain.FilePurpose;
import com.educonnect.file.domain.PrivateFile;
import com.educonnect.file.service.PrivateFileService;
import com.educonnect.notification.domain.Notification;
import com.educonnect.notification.repository.NotificationJpaRepository;
import com.educonnect.report.dto.ContractReportPanelDTO;
import com.educonnect.report.dto.MyReportsDTO;
import com.educonnect.report.dto.ReportContractInfoDTO;
import com.educonnect.report.dto.ReportCreateForm;
import com.educonnect.report.dto.ReportDecisionForm;
import com.educonnect.report.dto.ReportDetailDTO;
import com.educonnect.report.dto.ReportEvidenceDTO;
import com.educonnect.report.dto.ReportQueueDTO;
import com.educonnect.security.AccountPrincipal;
import com.educonnect.user.UserAccount;
import com.educonnect.user.repository.UserAccountJpaRepository;
import com.educonnect.user.service.AccountGuard;
import jakarta.validation.Validator;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * DAI-05 (TC05, hợp đồng A09): nghiệp vụ gửi báo cáo vi phạm từ học viên/gia sư và xử lý tranh chấp của quản trị viên.
 * Mọi quyết định trên báo cáo chỉ cập nhật trạng thái/kết luận, ghi nhật ký kiểm toán và thông báo; không trực tiếp chuyển tiền ví/ký quỹ.
 */
@Service
@Profile("db-dev")
@Transactional(readOnly = true)
public class ReportService {
    public static final int PAGE_SIZE = 10;
    public static final int MIN_DESCRIPTION_LENGTH = 10;
    public static final int MAX_DESCRIPTION_LENGTH = 2000;
    public static final int MIN_RESOLUTION_LENGTH = 10;
    public static final int MAX_RESOLUTION_LENGTH = 1500;
    public static final int MAX_EVIDENCE_FILES = 5;

    private static final DateTimeFormatter CODE_DATE = DateTimeFormatter.BASIC_ISO_DATE;

    private final AccountGuard guard;
    private final ReportJpaRepository reports;
    private final ReportEvidenceJpaRepository evidenceRepo;
    private final UserAccountJpaRepository users;
    private final ContractJpaRepository contracts;
    private final PrivateFileService storage;
    private final AuditLogJpaRepository audits;
    private final NotificationJpaRepository notifications;
    private final JdbcTemplate jdbc;
    private final Validator validator;

    public ReportService(AccountGuard guard, ReportJpaRepository reports, ReportEvidenceJpaRepository evidenceRepo,
                         UserAccountJpaRepository users, ContractJpaRepository contracts, PrivateFileService storage,
                         AuditLogJpaRepository audits, NotificationJpaRepository notifications,
                         JdbcTemplate jdbc, Validator validator) {
        this.guard = guard;
        this.reports = reports;
        this.evidenceRepo = evidenceRepo;
        this.users = users;
        this.contracts = contracts;
        this.storage = storage;
        this.audits = audits;
        this.notifications = notifications;
        this.jdbc = jdbc;
        this.validator = validator;
    }

    /** Kết quả ngắn gọn khi người dùng tạo báo cáo thành công. */
    public record CreatedReport(Long id, String publicCode) {}

    /** Thông tin đối tượng mục tiêu khi mở biểu mẫu báo cáo qua ?targetUserId=... */
    public record TargetPreview(Long userId, String displayName, String roleLabel) {}

    /** Gửi báo cáo mới kèm tối đa 5 tệp minh chứng riêng tư (A09). */
    @Transactional
    public CreatedReport submit(AccountPrincipal principal, ReportCreateForm form, List<MultipartFile> uploads) {
        UserAccount actor = requireReporter(principal);
        if (form == null) {
            throw ServiceProblem.invalid("Thiếu thông tin báo cáo.");
        }
        ReportReason reason = parseReason(form.getReasonCode());
        String description = normalizeText(form.getDescription());
        if (description.length() < MIN_DESCRIPTION_LENGTH || description.length() > MAX_DESCRIPTION_LENGTH) {
            throw ServiceProblem.invalid("Mô tả sự việc cần từ " + MIN_DESCRIPTION_LENGTH
                    + " đến " + MAX_DESCRIPTION_LENGTH + " ký tự.");
        }

        Long contractId = form.getRelatedContractId();
        Long targetUserId = resolveAndValidateTarget(actor, contractId, form.getTargetUserId());
        var target = users.findById(targetUserId)
                .orElseThrow(() -> ServiceProblem.notFound("Không tìm thấy người dùng bị báo cáo."));

        List<MultipartFile> filesToStore = collectNonEmptyFiles(uploads);
        if (filesToStore.size() > MAX_EVIDENCE_FILES) {
            throw ServiceProblem.invalid("Mỗi báo cáo chỉ đính kèm tối đa " + MAX_EVIDENCE_FILES + " tệp minh chứng.");
        }

        Instant now = Instant.now();
        Report report = Report.create();
        report.setPublicCode(generatePublicCode(now));
        report.setReporterUserId(actor.id());
        report.setTargetUserId(targetUserId);
        report.setRelatedContractId(contractId);
        report.setReasonCode(reason);
        report.setDescription(description);
        report.setStatus(ReportStatus.OPEN);
        report.setCreatedAt(now);
        Report saved = reports.saveAndFlush(report);

        for (MultipartFile upload : filesToStore) {
            PrivateFile stored = storage.store(actor.id(), FilePurpose.REPORT_EVIDENCE, upload);
            ReportEvidence link = ReportEvidence.create();
            link.setId(new ReportEvidenceId(saved.getId(), stored.getId()));
            evidenceRepo.saveAndFlush(link);
        }

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("publicCode", saved.getPublicCode());
        metadata.put("reasonCode", reason.name());
        metadata.put("status", ReportStatus.OPEN.name());
        metadata.put("evidenceCount", filesToStore.size());
        if (contractId != null) {
            metadata.put("relatedContractId", contractId);
        }
        saveAudit(actor.id(), "REPORT_CREATED", saved.getId(), targetUserId, metadata, now);
        saveNotification(actor.id(), saved.getId(),
                "report-created:" + saved.getId() + ":" + actor.id(),
                "Đã tiếp nhận báo cáo " + saved.getPublicCode(),
                "Báo cáo của bạn về " + target.getDisplayName() + " đã được ghi nhận và đang chờ quản trị viên xử lý.",
                now);

        return new CreatedReport(saved.getId(), saved.getPublicCode());
    }

    /** Danh sách báo cáo do chính người dùng đã gửi kèm các hợp đồng có thể chọn để báo cáo. */
    public MyReportsDTO myReports(AccountPrincipal principal, int page) {
        UserAccount actor = requireReporter(principal);
        int safePage = Math.max(0, page);
        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM reports WHERE reporter_user_id = ?", Long.class, actor.id());
        List<MyReportsDTO.Item> rows = jdbc.query("""
                SELECT r.id, r.public_code, r.reason_code, r.status, r.description,
                       r.target_user_id, tu.display_name AS target_name,
                       r.related_contract_id, c.public_code AS contract_code,
                       (SELECT COUNT(*) FROM report_evidence re WHERE re.report_id = r.id) AS evidence_count,
                       r.resolution, r.created_at, r.resolved_at
                FROM reports r
                JOIN user_accounts tu ON tu.id = r.target_user_id
                LEFT JOIN contracts c ON c.id = r.related_contract_id
                WHERE r.reporter_user_id = ?
                ORDER BY r.created_at DESC, r.id DESC
                LIMIT ? OFFSET ?
                """, myReportMapper(), actor.id(), PAGE_SIZE, (long) safePage * PAGE_SIZE);

        List<MyReportsDTO.TargetOption> targets = jdbc.query("""
                SELECT c.id AS contract_id, c.public_code AS contract_code, oi.title_snapshot AS course_title,
                       CASE WHEN c.learner_id = ? THEN c.tutor_id ELSE c.learner_id END AS target_user_id,
                       CASE WHEN c.learner_id = ? THEN tu.display_name ELSE lu.display_name END AS target_name,
                       CASE WHEN c.learner_id = ? THEN 'Gia sư' ELSE 'Học viên' END AS counterparty_role
                FROM contracts c
                JOIN order_items oi ON oi.id = c.order_item_id
                JOIN user_accounts lu ON lu.id = c.learner_id
                JOIN user_accounts tu ON tu.id = c.tutor_id
                WHERE c.learner_id = ? OR c.tutor_id = ?
                ORDER BY c.id DESC
                LIMIT 30
                """,
                (rs, i) -> new MyReportsDTO.TargetOption(
                        rs.getLong("contract_id"),
                        rs.getString("contract_code"),
                        rs.getString("course_title"),
                        rs.getLong("target_user_id"),
                        rs.getString("target_name"),
                        rs.getString("counterparty_role")),
                actor.id(), actor.id(), actor.id(), actor.id(), actor.id());

        return new MyReportsDTO(rows, safePage, PAGE_SIZE, total == null ? 0L : total, targets);
    }

    /** Chi tiết một báo cáo dành cho chính người gửi. */
    public ReportDetailDTO myReportDetail(AccountPrincipal principal, Long reportId) {
        UserAccount actor = requireReporter(principal);
        ReportDetailDTO detail = loadDetailById(reportId);
        if (!Objects.equals(detail.reporterUserId(), actor.id())) {
            throw ServiceProblem.forbidden("Bạn chỉ có thể xem báo cáo do chính mình gửi.");
        }
        return detail;
    }

    /** Tra trước tên đối tượng bị báo cáo khi mở liên kết /reports?targetUserId=... */
    public TargetPreview targetPreview(AccountPrincipal principal, Long targetUserId) {
        UserAccount actor = requireReporter(principal);
        if (targetUserId == null || targetUserId <= 0 || Objects.equals(actor.id(), targetUserId)) {
            return null;
        }
        List<TargetPreview> found = jdbc.query("""
                SELECT u.id, u.display_name,
                       (SELECT GROUP_CONCAT(r.role_code ORDER BY r.role_code SEPARATOR ',') FROM user_roles r WHERE r.user_id = u.id) AS roles
                FROM user_accounts u
                WHERE u.id = ?
                """, (rs, i) -> new TargetPreview(
                rs.getLong("id"),
                rs.getString("display_name"),
                roleDisplay(rs.getString("roles"))), targetUserId);
        return found.isEmpty() ? null : found.get(0);
    }

    /** Trạng thái và các báo cáo đã gửi cho một hợp đồng cụ thể (gắn trên chi tiết hợp đồng). */
    public ContractReportPanelDTO contractPanel(AccountPrincipal principal, Long contractId) {
        if (principal == null || contractId == null || contractId <= 0) {
            return ContractReportPanelDTO.empty();
        }
        boolean hasUserRole = principal.getAuthorities().stream()
                .anyMatch(a -> "ROLE_LEARNER".equals(a.getAuthority()) || "ROLE_TUTOR".equals(a.getAuthority()));
        if (!hasUserRole) {
            return ContractReportPanelDTO.empty();
        }
        List<ContractReportPanelDTO> rows = jdbc.query("""
                SELECT c.id, c.public_code, c.learner_id, c.tutor_id,
                       lu.display_name AS learner_name, tu.display_name AS tutor_name
                FROM contracts c
                JOIN user_accounts lu ON lu.id = c.learner_id
                JOIN user_accounts tu ON tu.id = c.tutor_id
                WHERE c.id = ?
                """, (rs, i) -> {
            long learnerId = rs.getLong("learner_id");
            long tutorId = rs.getLong("tutor_id");
            long uid = principal.getId();
            if (uid != learnerId && uid != tutorId) {
                return ContractReportPanelDTO.empty();
            }
            boolean viewerIsLearner = uid == learnerId;
            return new ContractReportPanelDTO(
                    rs.getLong("id"),
                    rs.getString("public_code"),
                    viewerIsLearner ? tutorId : learnerId,
                    viewerIsLearner ? rs.getString("tutor_name") : rs.getString("learner_name"),
                    viewerIsLearner ? "Gia sư" : "Học viên",
                    true,
                    true,
                    List.of());
        }, contractId);
        if (rows.isEmpty() || !rows.get(0).visible()) {
            return ContractReportPanelDTO.empty();
        }
        ContractReportPanelDTO base = rows.get(0);
        List<MyReportsDTO.Item> existing = jdbc.query("""
                SELECT r.id, r.public_code, r.reason_code, r.status, r.description,
                       r.target_user_id, tu.display_name AS target_name,
                       r.related_contract_id, c.public_code AS contract_code,
                       (SELECT COUNT(*) FROM report_evidence re WHERE re.report_id = r.id) AS evidence_count,
                       r.resolution, r.created_at, r.resolved_at
                FROM reports r
                JOIN user_accounts tu ON tu.id = r.target_user_id
                LEFT JOIN contracts c ON c.id = r.related_contract_id
                WHERE r.reporter_user_id = ? AND r.related_contract_id = ?
                ORDER BY r.created_at DESC, r.id DESC
                """, myReportMapper(), principal.getId(), contractId);
        return new ContractReportPanelDTO(base.contractId(), base.contractCode(), base.counterpartyId(),
                base.counterpartyName(), base.counterpartyRoleLabel(), true, true, existing);
    }

    /** Hàng đợi báo cáo & tranh chấp dành cho quản trị viên (/admin/reports). */
    public ReportQueueDTO adminQueue(AccountPrincipal principal, String statusParam, String reasonParam, String keyword, int page) {
        guard.require(principal, "ADMIN");
        int safePage = Math.max(0, page);
        String statusFilter = parseStatusFilter(statusParam);
        ReportReason reasonFilter = parseReasonFilter(reasonParam);
        String q = normalizeKeyword(keyword);

        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (!"all".equals(statusFilter)) {
            where.append(" AND r.status = ?");
            args.add(statusFilter);
        }
        if (reasonFilter != null) {
            where.append(" AND r.reason_code = ?");
            args.add(reasonFilter.name());
        }
        if (!q.isEmpty()) {
            String like = likePattern(q);
            boolean ascii = q.chars().allMatch(c -> c < 128);
            if (ascii) {
                where.append(" AND (r.public_code LIKE ? OR ru.display_name LIKE ? OR ru.email LIKE ?"
                        + " OR tu.display_name LIKE ? OR tu.email LIKE ? OR c.public_code LIKE ? OR r.description LIKE ?)");
                args.addAll(List.of(like, like, like, like, like, like, like));
            } else {
                where.append(" AND (ru.display_name LIKE ? OR tu.display_name LIKE ? OR r.description LIKE ?)");
                args.addAll(List.of(like, like, like));
            }
        }

        String joins = """
                 FROM reports r
                 JOIN user_accounts ru ON ru.id = r.reporter_user_id
                 JOIN user_accounts tu ON tu.id = r.target_user_id
                 LEFT JOIN contracts c ON c.id = r.related_contract_id
                 LEFT JOIN user_accounts au ON au.id = r.assigned_admin_id
                """;
        Long total = jdbc.queryForObject("SELECT COUNT(*)" + joins + where, Long.class, args.toArray());

        List<Object> dataArgs = new ArrayList<>(args);
        dataArgs.add(PAGE_SIZE);
        dataArgs.add((long) safePage * PAGE_SIZE);
        List<ReportQueueDTO.Row> rows = jdbc.query("""
                SELECT r.id, r.public_code, r.reason_code, r.status, r.description,
                       r.reporter_user_id, ru.display_name AS reporter_name, ru.email AS reporter_email,
                       r.target_user_id, tu.display_name AS target_name, tu.email AS target_email,
                       r.related_contract_id, c.public_code AS contract_code,
                       au.display_name AS assigned_admin_name,
                       (SELECT COUNT(*) FROM report_evidence re WHERE re.report_id = r.id) AS evidence_count,
                       r.created_at, r.resolved_at
                """ + joins + where + """
                 ORDER BY CASE r.status
                              WHEN 'OPEN' THEN 1
                              WHEN 'INVESTIGATING' THEN 2
                              WHEN 'RESOLVED' THEN 3
                              ELSE 4
                          END ASC,
                          r.created_at DESC,
                          r.id DESC
                 LIMIT ? OFFSET ?
                """, (rs, i) -> new ReportQueueDTO.Row(
                rs.getLong("id"),
                rs.getString("public_code"),
                ReportReason.valueOf(rs.getString("reason_code")),
                ReportStatus.valueOf(rs.getString("status")),
                rs.getString("description"),
                rs.getLong("reporter_user_id"),
                rs.getString("reporter_name"),
                rs.getString("reporter_email"),
                rs.getLong("target_user_id"),
                rs.getString("target_name"),
                rs.getString("target_email"),
                rs.getObject("related_contract_id") == null ? null : rs.getLong("related_contract_id"),
                rs.getString("contract_code"),
                rs.getString("assigned_admin_name"),
                rs.getInt("evidence_count"),
                instant(rs, "created_at"),
                instant(rs, "resolved_at")), dataArgs.toArray());

        Map<ReportStatus, Long> counts = new EnumMap<>(ReportStatus.class);
        jdbc.query("SELECT status, COUNT(*) AS total FROM reports GROUP BY status", rs -> {
            counts.put(ReportStatus.valueOf(rs.getString("status")), rs.getLong("total"));
        });
        long totalCount = counts.values().stream().mapToLong(Long::longValue).sum();

        return new ReportQueueDTO(rows, safePage, PAGE_SIZE, total == null ? 0L : total, counts, totalCount,
                statusFilter, reasonFilter == null ? "" : reasonFilter.name(), q);
    }

    /** Chi tiết vụ việc dành cho quản trị viên (/admin/report-detail). Hỗ trợ truyền id số hoặc publicCode. */
    public ReportDetailDTO adminDetail(AccountPrincipal principal, String idOrCode) {
        guard.require(principal, "ADMIN");
        if (idOrCode == null || idOrCode.isBlank()) {
            throw ServiceProblem.notFound("Không tìm thấy báo cáo.");
        }
        String trimmed = idOrCode.strip();
        Long id = parsePositiveLong(trimmed);
        if (id != null) {
            return loadDetailById(id);
        }
        Report byCode = reports.findByPublicCode(trimmed)
                .orElseThrow(() -> ServiceProblem.notFound("Không tìm thấy báo cáo."));
        return loadDetailById(byCode.getId());
    }

    /** Quản trị viên tiếp nhận xác minh (OPEN -> INVESTIGATING) hoặc kết luận (RESOLVED / DISMISSED). */
    @Transactional
    public ReportStatus decide(AccountPrincipal principal, Long reportId, ReportDecisionForm form) {
        UserAccount admin = guard.require(principal, "ADMIN");
        if (reportId == null || reportId <= 0) {
            throw ServiceProblem.notFound("Không tìm thấy báo cáo.");
        }
        var violations = validator.validate(form);
        if (!violations.isEmpty()) {
            throw ServiceProblem.invalid(violations.iterator().next().getMessage());
        }

        Report report = reports.findLockedById(reportId)
                .orElseThrow(() -> ServiceProblem.notFound("Không tìm thấy báo cáo."));

        String action = form.getAction();
        if ("investigate".equals(action)) {
            return moveToInvestigating(admin, report, form.getVersion());
        }

        ReportStatus targetStatus = "resolve".equals(action) ? ReportStatus.RESOLVED : ReportStatus.DISMISSED;
        String resolution = normalizeText(form.getResolution());
        if (resolution.length() < MIN_RESOLUTION_LENGTH || resolution.length() > MAX_RESOLUTION_LENGTH) {
            throw ServiceProblem.invalid("Vui lòng nhập kết luận xử lý từ "
                    + MIN_RESOLUTION_LENGTH + " đến " + MAX_RESOLUTION_LENGTH + " ký tự.");
        }

        if (report.getStatus() == targetStatus
                && Objects.equals(report.getResolvedBy(), admin.id())
                && Objects.equals(report.getResolution(), resolution)) {
            return targetStatus;
        }
        if (report.getStatus() == ReportStatus.RESOLVED || report.getStatus() == ReportStatus.DISMISSED) {
            throw ServiceProblem.conflict("Báo cáo này đã có kết luận cuối cùng và không thể thay đổi.");
        }
        if (!Objects.equals(report.getVersion(), form.getVersion())) {
            throw ServiceProblem.conflict("Báo cáo vừa được cập nhật. Hãy tải lại trang để xem trạng thái mới nhất.");
        }

        ReportStatus previous = report.getStatus();
        Instant now = Instant.now();
        if (report.getAssignedAdminId() == null) {
            report.setAssignedAdminId(admin.id());
        }
        report.setStatus(targetStatus);
        report.setResolution(resolution);
        report.setResolvedBy(admin.id());
        report.setResolvedAt(now);
        reports.saveAndFlush(report);

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("publicCode", report.getPublicCode());
        metadata.put("from", previous.name());
        metadata.put("to", targetStatus.name());
        metadata.put("decision", targetStatus.name());
        metadata.put("reason", resolution);
        saveAudit(admin.id(), "REPORT_DECIDED", report.getId(), report.getTargetUserId(), metadata, now);

        String verTag = String.valueOf(report.getVersion());
        boolean resolved = targetStatus == ReportStatus.RESOLVED;
        saveNotification(report.getReporterUserId(), report.getId(),
                "report-decided:" + report.getId() + ":reporter:" + verTag,
                resolved ? "Báo cáo " + report.getPublicCode() + " đã được xử lý"
                        : "Báo cáo " + report.getPublicCode() + " đã được bác bỏ",
                "Kết luận của quản trị viên: " + abbreviate(resolution, 800),
                now);
        if (resolved) {
            saveNotification(report.getTargetUserId(), report.getId(),
                    "report-decided:" + report.getId() + ":target:" + verTag,
                    "Kết luận xử lý phản ánh " + report.getPublicCode(),
                    "Quản trị viên đã kết luận vụ việc liên quan đến tài khoản của bạn. Kết luận: " + abbreviate(resolution, 800),
                    now);
        }
        return targetStatus;
    }

    private ReportStatus moveToInvestigating(UserAccount admin, Report report, Long version) {
        if (report.getStatus() == ReportStatus.INVESTIGATING
                && Objects.equals(report.getAssignedAdminId(), admin.id())) {
            return ReportStatus.INVESTIGATING;
        }
        if (report.getStatus() != ReportStatus.OPEN) {
            throw ServiceProblem.conflict("Chỉ báo cáo ở trạng thái Mới tiếp nhận mới chuyển sang Đang xác minh.");
        }
        if (!Objects.equals(report.getVersion(), version)) {
            throw ServiceProblem.conflict("Báo cáo vừa được cập nhật. Hãy tải lại trang để xem trạng thái mới nhất.");
        }

        Instant now = Instant.now();
        report.setStatus(ReportStatus.INVESTIGATING);
        report.setAssignedAdminId(admin.id());
        report.setResolution(null);
        report.setResolvedBy(null);
        report.setResolvedAt(null);
        reports.saveAndFlush(report);

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("publicCode", report.getPublicCode());
        metadata.put("from", ReportStatus.OPEN.name());
        metadata.put("to", ReportStatus.INVESTIGATING.name());
        metadata.put("assignedAdminId", admin.id());
        saveAudit(admin.id(), "REPORT_INVESTIGATED", report.getId(), report.getTargetUserId(), metadata, now);
        saveNotification(report.getReporterUserId(), report.getId(),
                "report-investigating:" + report.getId() + ":" + report.getVersion(),
                "Báo cáo " + report.getPublicCode() + " đang được xác minh",
                "Quản trị viên " + admin.displayName() + " đã tiếp nhận hồ sơ báo cáo của bạn để đối chiếu.",
                now);
        return ReportStatus.INVESTIGATING;
    }

    private UserAccount requireReporter(AccountPrincipal principal) {
        UserAccount actor = guard.require(principal, null);
        boolean allowed = actor.roles().contains("LEARNER") || actor.roles().contains("TUTOR");
        if (!allowed) {
            throw ServiceProblem.forbidden("Chỉ học viên hoặc gia sư mới được gửi và theo dõi báo cáo cá nhân.");
        }
        return actor;
    }

    private Long resolveAndValidateTarget(UserAccount actor, Long contractId, Long formTargetUserId) {
        Long effectiveTargetId = formTargetUserId;
        if (contractId != null) {
            if (contractId <= 0) {
                throw ServiceProblem.invalid("Mã hợp đồng liên quan không hợp lệ.");
            }
            Contract contract = contracts.findById(contractId)
                    .orElseThrow(() -> ServiceProblem.notFound("Không tìm thấy hợp đồng liên quan."));
            boolean isLearner = Objects.equals(contract.getLearnerId(), actor.id());
            boolean isTutor = Objects.equals(contract.getTutorId(), actor.id());
            if (!isLearner && !isTutor) {
                throw ServiceProblem.forbidden("Bạn chỉ có thể gắn báo cáo với hợp đồng của chính mình.");
            }
            Long counterpartyId = isLearner ? contract.getTutorId() : contract.getLearnerId();
            if (effectiveTargetId != null && !Objects.equals(effectiveTargetId, counterpartyId)) {
                throw ServiceProblem.invalid("Người bị báo cáo không khớp với đối tác trong hợp đồng đã chọn.");
            }
            effectiveTargetId = counterpartyId;
        }
        if (effectiveTargetId == null || effectiveTargetId <= 0) {
            throw ServiceProblem.invalid("Vui lòng chọn đối tượng hoặc hợp đồng liên quan để báo cáo.");
        }
        if (Objects.equals(actor.id(), effectiveTargetId)) {
            throw ServiceProblem.invalid("Bạn không thể tự báo cáo chính mình.");
        }
        return effectiveTargetId;
    }

    private ReportDetailDTO loadDetailById(Long reportId) {
        if (reportId == null || reportId <= 0) {
            throw ServiceProblem.notFound("Không tìm thấy báo cáo.");
        }
        List<ReportDetailDTO> rows = jdbc.query("""
                SELECT r.id, r.public_code, r.reason_code, r.status, r.description,
                       r.reporter_user_id, ru.display_name AS reporter_name, ru.email AS reporter_email,
                       (SELECT GROUP_CONCAT(ur1.role_code ORDER BY ur1.role_code SEPARATOR ',') FROM user_roles ur1 WHERE ur1.user_id = ru.id) AS reporter_roles,
                       r.target_user_id, tu.display_name AS target_name, tu.email AS target_email,
                       (SELECT GROUP_CONCAT(ur2.role_code ORDER BY ur2.role_code SEPARATOR ',') FROM user_roles ur2 WHERE ur2.user_id = tu.id) AS target_roles,
                       r.related_contract_id, r.assigned_admin_id, au.display_name AS assigned_admin_name,
                       r.resolution, r.resolved_by, rbu.display_name AS resolved_by_name,
                       r.resolved_at, r.version, r.created_at
                FROM reports r
                JOIN user_accounts ru ON ru.id = r.reporter_user_id
                JOIN user_accounts tu ON tu.id = r.target_user_id
                LEFT JOIN user_accounts au ON au.id = r.assigned_admin_id
                LEFT JOIN user_accounts rbu ON rbu.id = r.resolved_by
                WHERE r.id = ?
                """, (rs, i) -> {
            Long contractId = rs.getObject("related_contract_id") == null ? null : rs.getLong("related_contract_id");
            return new ReportDetailDTO(
                    rs.getLong("id"),
                    rs.getString("public_code"),
                    ReportReason.valueOf(rs.getString("reason_code")),
                    ReportStatus.valueOf(rs.getString("status")),
                    rs.getString("description"),
                    rs.getLong("reporter_user_id"),
                    rs.getString("reporter_name"),
                    rs.getString("reporter_email"),
                    roleDisplay(rs.getString("reporter_roles")),
                    rs.getLong("target_user_id"),
                    rs.getString("target_name"),
                    rs.getString("target_email"),
                    roleDisplay(rs.getString("target_roles")),
                    contractId == null ? null : loadContractInfo(contractId),
                    loadEvidence(rs.getLong("id")),
                    rs.getObject("assigned_admin_id") == null ? null : rs.getLong("assigned_admin_id"),
                    rs.getString("assigned_admin_name"),
                    rs.getString("resolution"),
                    rs.getObject("resolved_by") == null ? null : rs.getLong("resolved_by"),
                    rs.getString("resolved_by_name"),
                    instant(rs, "resolved_at"),
                    rs.getLong("version"),
                    instant(rs, "created_at"));
        }, reportId);

        if (rows.isEmpty()) {
            throw ServiceProblem.notFound("Không tìm thấy báo cáo.");
        }
        return rows.get(0);
    }

    private ReportContractInfoDTO loadContractInfo(Long contractId) {
        List<ReportContractInfoDTO> list = jdbc.query("""
                SELECT c.id, c.public_code, o.public_code AS order_code, oi.title_snapshot,
                       c.status AS contract_status, oi.line_amount,
                       COALESCE((
                           SELECT SUM(CASE WHEN le.entry_side = 'CREDIT' THEN le.amount
                                           WHEN le.entry_side = 'DEBIT' THEN -le.amount ELSE 0 END)
                           FROM escrow_accounts ea
                           JOIN ledger_entries le ON le.ledger_account_id = ea.ledger_account_id
                           WHERE ea.contract_id = c.id
                       ), 0) AS held_amount,
                       COALESCE((
                           SELECT SUM(cs.amount) FROM contract_sessions cs
                           WHERE cs.contract_id = c.id AND cs.status = 'RELEASED'
                       ), 0) AS released_amount
                FROM contracts c
                JOIN order_items oi ON oi.id = c.order_item_id
                JOIN orders o ON o.id = oi.order_id
                WHERE c.id = ?
                """, (rs, i) -> new ReportContractInfoDTO(
                rs.getLong("id"),
                rs.getString("public_code"),
                rs.getString("order_code"),
                rs.getString("title_snapshot"),
                rs.getString("contract_status"),
                rs.getBigDecimal("line_amount"),
                nonNegative(rs.getBigDecimal("held_amount")),
                nonNegative(rs.getBigDecimal("released_amount"))), contractId);
        return list.isEmpty() ? null : list.get(0);
    }

    private List<ReportEvidenceDTO> loadEvidence(Long reportId) {
        return jdbc.query("""
                SELECT pf.id, pf.original_name, pf.mime_type, pf.byte_size, pf.created_at
                FROM report_evidence re
                JOIN private_files pf ON pf.id = re.file_id
                WHERE re.report_id = ?
                ORDER BY pf.id ASC
                """, (rs, i) -> new ReportEvidenceDTO(
                rs.getLong("id"),
                rs.getString("original_name"),
                rs.getString("mime_type"),
                rs.getLong("byte_size"),
                instant(rs, "created_at")), reportId);
    }

    private void saveAudit(Long actorUserId, String actionCode, Long reportId, Long targetUserId,
                           Map<String, Object> metadata, Instant now) {
        AuditLog log = AuditLog.create();
        log.setActorUserId(actorUserId);
        log.setActionCode(actionCode);
        log.setReportId(reportId);
        log.setTargetUserId(targetUserId);
        log.setMetadata(metadata);
        log.setCreatedAt(now);
        audits.saveAndFlush(log);
    }

    private void saveNotification(Long recipientUserId, Long reportId, String eventKey,
                                  String title, String body, Instant now) {
        Notification notice = Notification.create();
        notice.setRecipientUserId(recipientUserId);
        notice.setReportId(reportId);
        notice.setEventKey(eventKey);
        notice.setNotificationType("REPORT_STATUS");
        notice.setTitle(abbreviate(title, 180));
        notice.setBody(abbreviate(body, 1000));
        notice.setCreatedAt(now);
        notifications.saveAndFlush(notice);
    }

    private static List<MultipartFile> collectNonEmptyFiles(List<MultipartFile> uploads) {
        if (uploads == null || uploads.isEmpty()) return List.of();
        List<MultipartFile> clean = new ArrayList<>();
        for (MultipartFile file : uploads) {
            if (file != null && !file.isEmpty()) {
                clean.add(file);
            }
        }
        return clean;
    }

    private static ReportReason parseReason(String raw) {
        if (raw == null || raw.isBlank()) {
            throw ServiceProblem.invalid("Vui lòng chọn lý do báo cáo.");
        }
        try {
            return ReportReason.valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw ServiceProblem.invalid("Lý do báo cáo không hợp lệ.");
        }
    }

    private static ReportReason parseReasonFilter(String raw) {
        if (raw == null || raw.isBlank() || "all".equalsIgnoreCase(raw.strip())) return null;
        return parseReason(raw);
    }

    private static String parseStatusFilter(String raw) {
        if (raw == null || raw.isBlank() || "all".equalsIgnoreCase(raw.strip())) return "all";
        try {
            return ReportStatus.valueOf(raw.strip().toUpperCase(Locale.ROOT)).name();
        } catch (IllegalArgumentException invalid) {
            throw ServiceProblem.invalid("Trạng thái lọc báo cáo không hợp lệ.");
        }
    }

    private static String normalizeKeyword(String raw) {
        String q = raw == null ? "" : raw.strip();
        if (q.length() > 100) {
            throw ServiceProblem.invalid("Từ khóa tìm kiếm tối đa 100 ký tự.");
        }
        return q;
    }

    private static String likePattern(String q) {
        return "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    private static String normalizeText(String raw) {
        return raw == null ? "" : raw.strip().replaceAll("\\s+", " ");
    }

    private static String abbreviate(String text, int maxLength) {
        if (text == null || text.length() <= maxLength) return text == null ? "" : text;
        return text.substring(0, Math.max(0, maxLength - 3)) + "...";
    }

    private static String generatePublicCode(Instant now) {
        String date = CODE_DATE.format(now.atOffset(ZoneOffset.UTC));
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase(Locale.ROOT);
        return "RPT-" + date + "-" + suffix;
    }

    private static BigDecimal nonNegative(BigDecimal value) {
        if (value == null || value.signum() < 0) return BigDecimal.ZERO;
        return value;
    }

    private static Long parsePositiveLong(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            long parsed = Long.parseLong(raw.strip());
            return parsed > 0 ? parsed : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String roleDisplay(String rolesCsv) {
        if (rolesCsv == null || rolesCsv.isBlank()) return "Thành viên";
        List<String> labels = new ArrayList<>();
        for (String role : rolesCsv.split(",")) {
            switch (role.strip()) {
                case "ADMIN" -> labels.add("Quản trị viên");
                case "TUTOR" -> labels.add("Gia sư");
                case "LEARNER" -> labels.add("Học viên");
                default -> {}
            }
        }
        return labels.isEmpty() ? "Thành viên" : String.join(" · ", labels);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        LocalDateTime time = rs.getObject(column, LocalDateTime.class);
        return time == null ? null : time.toInstant(ZoneOffset.UTC);
    }

    private static RowMapper<MyReportsDTO.Item> myReportMapper() {
        return (rs, i) -> new MyReportsDTO.Item(
                rs.getLong("id"),
                rs.getString("public_code"),
                ReportReason.valueOf(rs.getString("reason_code")),
                ReportStatus.valueOf(rs.getString("status")),
                rs.getString("description"),
                rs.getLong("target_user_id"),
                rs.getString("target_name"),
                rs.getObject("related_contract_id") == null ? null : rs.getLong("related_contract_id"),
                rs.getString("contract_code"),
                rs.getInt("evidence_count"),
                rs.getString("resolution"),
                instant(rs, "created_at"),
                instant(rs, "resolved_at"));
    }
}
