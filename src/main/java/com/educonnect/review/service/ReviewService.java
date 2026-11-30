package com.educonnect.review.service;

import com.educonnect.admin.domain.AuditLog;
import com.educonnect.admin.repository.AuditLogJpaRepository;
import com.educonnect.common.exception.ServiceProblem;
import com.educonnect.contract.domain.Contract;
import com.educonnect.contract.domain.ContractStatus;
import com.educonnect.lesson.domain.Review;
import com.educonnect.lesson.domain.ReviewStatus;
import com.educonnect.lesson.repository.ReviewJpaRepository;
import com.educonnect.notification.domain.Notification;
import com.educonnect.notification.repository.NotificationJpaRepository;
import com.educonnect.review.dto.ContractReviewStateDTO;
import com.educonnect.review.dto.RatingAggregateDTO;
import com.educonnect.review.dto.ReviewForm;
import com.educonnect.review.dto.ReviewItemDTO;
import com.educonnect.review.dto.ReviewSectionDTO;
import com.educonnect.security.AccountPrincipal;
import com.educonnect.user.service.AccountGuard;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * DAI-04 (TC04, hợp đồng bàn giao A08): đánh giá sau khi hoàn thành hợp đồng và tổng hợp điểm đánh giá công khai.
 * Mọi thao tác ghi đều kiểm quyền tại máy chủ, kiểm chủ hợp đồng, kiểm trạng thái COMPLETED và chống đánh giá trùng.
 */
@Service
@Profile("db-dev")
public class ReviewService {
    public static final int PAGE_SIZE = 5;
    public static final int MIN_COMMENT_LENGTH = 10;
    public static final int MAX_COMMENT_LENGTH = 1000;
    public static final int MIN_MODERATION_REASON = 10;
    public static final int MAX_MODERATION_REASON = 500;

    private final AccountGuard guard;
    private final ReviewJpaRepository reviews;
    private final AuditLogJpaRepository audits;
    private final NotificationJpaRepository notifications;
    private final EntityManager em;
    private final JdbcTemplate jdbc;

    public ReviewService(AccountGuard guard, ReviewJpaRepository reviews, AuditLogJpaRepository audits,
                         NotificationJpaRepository notifications, EntityManager em, JdbcTemplate jdbc) {
        this.guard = guard;
        this.reviews = reviews;
        this.audits = audits;
        this.notifications = notifications;
        this.em = em;
        this.jdbc = jdbc;
    }

    /** Học viên gửi đánh giá duy nhất cho hợp đồng đã hoàn thành của chính mình. */
    @Transactional
    public ReviewItemDTO submit(AccountPrincipal principal, ReviewForm form) {
        var learner = guard.require(principal, "LEARNER");
        if (form == null || form.getContractId() == null || form.getContractId() <= 0) {
            throw ServiceProblem.invalid("Thiếu mã hợp đồng hợp lệ để đánh giá.");
        }
        Integer rating = form.getRating();
        if (rating == null || rating < 1 || rating > 5) {
            throw ServiceProblem.invalid("Số sao đánh giá phải nằm trong khoảng từ 1 đến 5.");
        }
        String comment = normalizeText(form.getComment());
        if (comment.length() < MIN_COMMENT_LENGTH || comment.length() > MAX_COMMENT_LENGTH) {
            throw ServiceProblem.invalid("Nhận xét cần từ " + MIN_COMMENT_LENGTH + " đến " + MAX_COMMENT_LENGTH + " ký tự.");
        }

        Contract contract = em.find(Contract.class, form.getContractId(), LockModeType.PESSIMISTIC_WRITE);
        if (contract == null) {
            throw ServiceProblem.notFound("Không tìm thấy hợp đồng cần đánh giá.");
        }
        if (!Objects.equals(contract.getLearnerId(), learner.id())) {
            throw ServiceProblem.forbidden("Bạn không có quyền gửi đánh giá cho hợp đồng này.");
        }
        if (contract.getStatus() != ContractStatus.COMPLETED) {
            throw ServiceProblem.conflict("Chỉ có thể gửi đánh giá sau khi hợp đồng đã hoàn thành.");
        }
        if (reviews.existsByContractId(contract.getId())) {
            throw ServiceProblem.conflict("Hợp đồng này đã được bạn đánh giá rồi.");
        }

        Instant now = Instant.now();
        Review entity = Review.create();
        entity.setContractId(contract.getId());
        entity.setReviewerUserId(learner.id());
        entity.setRating(rating.byteValue());
        entity.setComment(comment);
        entity.setStatus(ReviewStatus.PUBLISHED);
        entity.setCreatedAt(now);
        try {
            reviews.saveAndFlush(entity);
        } catch (DataIntegrityViolationException duplicate) {
            throw ServiceProblem.conflict("Hợp đồng này đã được bạn đánh giá rồi.");
        }

        AuditLog log = AuditLog.create();
        log.setActorUserId(learner.id());
        log.setTargetUserId(contract.getTutorId());
        log.setActionCode("REVIEW_CREATED");
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("reviewId", entity.getId());
        metadata.put("contractId", contract.getId());
        metadata.put("contractCode", contract.getPublicCode());
        metadata.put("tutorId", contract.getTutorId());
        metadata.put("rating", rating);
        log.setMetadata(metadata);
        log.setCreatedAt(now);
        audits.saveAndFlush(log);

        Notification notice = Notification.create();
        notice.setRecipientUserId(contract.getTutorId());
        notice.setEventKey("review-created:" + contract.getId());
        notice.setNotificationType("REVIEW_CREATED");
        notice.setTitle("Bạn vừa nhận được đánh giá " + rating + " sao");
        notice.setBody("Học viên " + learner.displayName() + " vừa đánh giá hợp đồng " + contract.getPublicCode()
                + ": \"" + abbreviate(comment, 220) + "\"");
        notice.setCreatedAt(now);
        notifications.saveAndFlush(notice);

        String courseTitle = loadCourseTitle(contract.getId());
        return new ReviewItemDTO(entity.getId(), contract.getId(), learner.displayName(), rating, comment, courseTitle, now, false);
    }

    /** Học viên chỉnh sửa đánh giá công khai (PUBLISHED) của chính mình kèm nhật ký đối soát (Q09). */
    @Transactional
    public ReviewItemDTO update(AccountPrincipal principal, ReviewForm form) {
        var learner = guard.require(principal, "LEARNER");
        if (form == null || form.getContractId() == null || form.getContractId() <= 0) {
            throw ServiceProblem.invalid("Thiếu mã hợp đồng hợp lệ để cập nhật đánh giá.");
        }
        Integer rating = form.getRating();
        if (rating == null || rating < 1 || rating > 5) {
            throw ServiceProblem.invalid("Số sao đánh giá phải nằm trong khoảng từ 1 đến 5.");
        }
        String comment = normalizeText(form.getComment());
        if (comment.length() < MIN_COMMENT_LENGTH || comment.length() > MAX_COMMENT_LENGTH) {
            throw ServiceProblem.invalid("Nhận xét cần từ " + MIN_COMMENT_LENGTH + " đến " + MAX_COMMENT_LENGTH + " ký tự.");
        }

        Contract contract = em.find(Contract.class, form.getContractId(), LockModeType.PESSIMISTIC_WRITE);
        if (contract == null) {
            throw ServiceProblem.notFound("Không tìm thấy hợp đồng cần cập nhật đánh giá.");
        }
        if (!Objects.equals(contract.getLearnerId(), learner.id())) {
            throw ServiceProblem.forbidden("Bạn không có quyền chỉnh sửa đánh giá của hợp đồng này.");
        }

        Review existingRef = reviews.findByContractId(contract.getId())
                .orElseThrow(() -> ServiceProblem.notFound("Hợp đồng này chưa có đánh giá để chỉnh sửa."));
        Review review = em.find(Review.class, existingRef.getId(), LockModeType.PESSIMISTIC_WRITE);
        if (review == null) {
            throw ServiceProblem.notFound("Không tìm thấy đánh giá cần chỉnh sửa.");
        }
        if (!Objects.equals(review.getReviewerUserId(), learner.id())) {
            throw ServiceProblem.forbidden("Bạn không có quyền chỉnh sửa đánh giá này.");
        }
        if (review.getStatus() != ReviewStatus.PUBLISHED) {
            throw ServiceProblem.conflict("Đánh giá đang tạm ẩn để kiểm duyệt nên không thể chỉnh sửa.");
        }

        int previousRating = review.getRating() == null ? rating : review.getRating().intValue();
        String previousComment = review.getComment() == null ? "" : review.getComment();
        if (previousRating == rating && previousComment.equals(comment)) {
            String courseTitle = loadCourseTitle(contract.getId());
            return new ReviewItemDTO(review.getId(), contract.getId(), learner.displayName(),
                    rating, comment, courseTitle, review.getCreatedAt(), false);
        }

        Instant now = Instant.now();
        review.setRating(rating.byteValue());
        review.setComment(comment);
        reviews.saveAndFlush(review);

        AuditLog log = AuditLog.create();
        log.setActorUserId(learner.id());
        log.setTargetUserId(contract.getTutorId());
        log.setActionCode("REVIEW_UPDATED");
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("reviewId", review.getId());
        metadata.put("contractId", contract.getId());
        metadata.put("contractCode", contract.getPublicCode());
        metadata.put("previousRating", previousRating);
        metadata.put("rating", rating);
        log.setMetadata(metadata);
        log.setCreatedAt(now);
        audits.saveAndFlush(log);

        String courseTitle = loadCourseTitle(contract.getId());
        return new ReviewItemDTO(review.getId(), contract.getId(), learner.displayName(),
                rating, comment, courseTitle, review.getCreatedAt(), false);
    }

    /** Trạng thái đánh giá hiển thị trong chi tiết hợp đồng của học viên hoặc gia sư. */
    @Transactional(readOnly = true)
    public ContractReviewStateDTO contractState(AccountPrincipal principal, Long contractId) {
        if (principal == null || contractId == null || contractId <= 0) {
            return ContractReviewStateDTO.empty();
        }
        List<ContractSummaryRow> rows = jdbc.query("""
                SELECT c.id, c.learner_id, c.tutor_id, c.status
                FROM contracts c
                WHERE c.id = ?
                """, (rs, i) -> new ContractSummaryRow(
                rs.getLong("id"),
                rs.getLong("learner_id"),
                rs.getLong("tutor_id"),
                rs.getString("status")), contractId);
        if (rows.isEmpty()) {
            return ContractReviewStateDTO.empty();
        }
        ContractSummaryRow c = rows.get(0);
        boolean isLearner = Objects.equals(c.learnerId(), principal.getId());
        boolean isTutor = Objects.equals(c.tutorId(), principal.getId());
        if (!isLearner && !isTutor) {
            return ContractReviewStateDTO.empty();
        }

        List<ReviewItemDTO> existingList = jdbc.query("""
                SELECT r.id, r.contract_id, u.display_name AS reviewer_name, r.rating, r.comment,
                       oi.title_snapshot AS course_title, r.created_at, r.status
                FROM reviews r
                JOIN contracts c ON c.id = r.contract_id
                JOIN order_items oi ON oi.id = c.order_item_id
                JOIN user_accounts u ON u.id = r.reviewer_user_id
                WHERE r.contract_id = ?
                """, this::mapReviewRow, contractId);

        ReviewItemDTO existing = existingList.isEmpty() ? null : existingList.get(0);
        if (existing != null && existing.hidden() && isTutor) {
            existing = null;
        }

        boolean completed = ContractStatus.COMPLETED.name().equals(c.status());
        boolean eligible = isLearner && completed && existing == null;
        String reason = null;
        if (isLearner && existing == null && !completed) {
            reason = switch (c.status()) {
                case "AWAITING_PAYMENT", "ACTIVE" ->
                        "Bạn có thể gửi đánh giá sau khi hoàn thành toàn bộ buổi học của hợp đồng này.";
                case "CANCELLATION_PENDING", "CANCELLED" ->
                        "Hợp đồng đã hủy không thuộc diện gửi đánh giá.";
                default -> null;
            };
        }
        boolean visible = isLearner || existing != null;
        return new ContractReviewStateDTO(contractId, visible, isLearner, eligible, reason, existing);
    }

    /** Hợp đồng A08: tổng hợp và danh sách đánh giá công khai (PUBLISHED) của một gia sư đủ điều kiện công khai. */
    @Transactional(readOnly = true)
    public ReviewSectionDTO forTutor(Long tutorId, int page) {
        if (tutorId == null || tutorId <= 0) {
            return ReviewSectionDTO.empty();
        }
        int safePage = Math.max(0, page);
        RatingAggregateDTO summary = loadTutorSummary(tutorId);
        if (!summary.hasReviews()) {
            return new ReviewSectionDTO(summary, List.of(), 0, PAGE_SIZE, 0L);
        }
        List<ReviewItemDTO> items = jdbc.query("""
                SELECT r.id, r.contract_id, u.display_name AS reviewer_name, r.rating, r.comment,
                       oi.title_snapshot AS course_title, r.created_at, r.status
                FROM reviews r
                JOIN contracts c ON c.id = r.contract_id
                JOIN order_items oi ON oi.id = c.order_item_id
                JOIN user_accounts u ON u.id = r.reviewer_user_id
                JOIN tutor_profiles tp ON tp.user_id = c.tutor_id
                JOIN user_accounts tu ON tu.id = tp.user_id
                WHERE c.tutor_id = ?
                  AND r.status = 'PUBLISHED'
                  AND tp.review_status = 'APPROVED'
                  AND tu.status = 'ACTIVE'
                  AND tu.email_verified_at IS NOT NULL
                ORDER BY r.created_at DESC, r.id DESC
                LIMIT ? OFFSET ?
                """, this::mapReviewRow, tutorId, PAGE_SIZE, (long) safePage * PAGE_SIZE);
        return new ReviewSectionDTO(summary, items, safePage, PAGE_SIZE, summary.totalReviews());
    }

    /** Hợp đồng A08: tổng hợp và danh sách đánh giá công khai (PUBLISHED) gắn với một khóa học. */
    @Transactional(readOnly = true)
    public ReviewSectionDTO forOffering(Long offeringId, int page) {
        if (offeringId == null || offeringId <= 0) {
            return ReviewSectionDTO.empty();
        }
        int safePage = Math.max(0, page);
        RatingAggregateDTO summary = loadOfferingSummary(offeringId);
        if (!summary.hasReviews()) {
            return new ReviewSectionDTO(summary, List.of(), 0, PAGE_SIZE, 0L);
        }
        List<ReviewItemDTO> items = jdbc.query("""
                SELECT r.id, r.contract_id, u.display_name AS reviewer_name, r.rating, r.comment,
                       oi.title_snapshot AS course_title, r.created_at, r.status
                FROM reviews r
                JOIN contracts c ON c.id = r.contract_id
                JOIN order_items oi ON oi.id = c.order_item_id
                JOIN registration_sources rs ON rs.id = oi.registration_source_id
                JOIN user_accounts u ON u.id = r.reviewer_user_id
                JOIN tutor_profiles tp ON tp.user_id = c.tutor_id
                JOIN user_accounts tu ON tu.id = tp.user_id
                WHERE rs.offering_id = ?
                  AND r.status = 'PUBLISHED'
                  AND tp.review_status = 'APPROVED'
                  AND tu.status = 'ACTIVE'
                  AND tu.email_verified_at IS NOT NULL
                ORDER BY r.created_at DESC, r.id DESC
                LIMIT ? OFFSET ?
                """, this::mapReviewRow, offeringId, PAGE_SIZE, (long) safePage * PAGE_SIZE);
        return new ReviewSectionDTO(summary, items, safePage, PAGE_SIZE, summary.totalReviews());
    }

    /** Hợp đồng A08: tải nhanh điểm đánh giá trung bình theo lô cho danh sách gia sư (dùng cho tìm kiếm/sắp xếp DAT-02). */
    @Transactional(readOnly = true)
    public Map<Long, RatingAggregateDTO> tutorRatings(Collection<Long> tutorIds) {
        if (tutorIds == null || tutorIds.isEmpty()) {
            return Map.of();
        }
        List<Long> validIds = tutorIds.stream().filter(id -> id != null && id > 0).distinct().toList();
        if (validIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, RatingAggregateDTO> result = new LinkedHashMap<>();
        for (Long id : validIds) {
            result.put(id, RatingAggregateDTO.empty());
        }
        String placeholders = String.join(",", validIds.stream().map(id -> "?").toList());
        String sql = """
                SELECT c.tutor_id,
                       SUM(CASE WHEN r.rating = 5 THEN 1 ELSE 0 END) AS s5,
                       SUM(CASE WHEN r.rating = 4 THEN 1 ELSE 0 END) AS s4,
                       SUM(CASE WHEN r.rating = 3 THEN 1 ELSE 0 END) AS s3,
                       SUM(CASE WHEN r.rating = 2 THEN 1 ELSE 0 END) AS s2,
                       SUM(CASE WHEN r.rating = 1 THEN 1 ELSE 0 END) AS s1
                FROM reviews r
                JOIN contracts c ON c.id = r.contract_id
                JOIN tutor_profiles tp ON tp.user_id = c.tutor_id
                JOIN user_accounts tu ON tu.id = tp.user_id
                WHERE c.tutor_id IN (""" + placeholders + """
                )
                  AND r.status = 'PUBLISHED'
                  AND tp.review_status = 'APPROVED'
                  AND tu.status = 'ACTIVE'
                  AND tu.email_verified_at IS NOT NULL
                GROUP BY c.tutor_id
                """;
        jdbc.query(sql, (RowCallbackHandler) rs -> {
            long tutorId = rs.getLong("tutor_id");
            result.put(tutorId, RatingAggregateDTO.of(
                    rs.getLong("s5"),
                    rs.getLong("s4"),
                    rs.getLong("s3"),
                    rs.getLong("s2"),
                    rs.getLong("s1")));
        }, validIds.toArray());
        return result;
    }

    /** Quản trị viên ẩn hoặc khôi phục đánh giá vi phạm kèm lý do và nhật ký đối soát. */
    @Transactional
    public ReviewStatus moderate(AccountPrincipal principal, Long reviewId, ReviewStatus targetStatus, String rawReason) {
        var admin = guard.require(principal, "ADMIN");
        if (reviewId == null || reviewId <= 0 || targetStatus == null) {
            throw ServiceProblem.invalid("Thiếu mã đánh giá hoặc trạng thái kiểm duyệt hợp lệ.");
        }
        String reason = normalizeText(rawReason);
        if (targetStatus == ReviewStatus.HIDDEN
                && (reason.length() < MIN_MODERATION_REASON || reason.length() > MAX_MODERATION_REASON)) {
            throw ServiceProblem.invalid("Lý do ẩn đánh giá cần từ " + MIN_MODERATION_REASON
                    + " đến " + MAX_MODERATION_REASON + " ký tự.");
        }

        Review review = em.find(Review.class, reviewId, LockModeType.PESSIMISTIC_WRITE);
        if (review == null) {
            throw ServiceProblem.notFound("Không tìm thấy đánh giá cần kiểm duyệt.");
        }
        if (review.getStatus() == targetStatus) {
            return targetStatus;
        }

        ReviewStatus previous = review.getStatus();
        Instant now = Instant.now();
        review.setStatus(targetStatus);
        reviews.saveAndFlush(review);

        AuditLog log = AuditLog.create();
        log.setActorUserId(admin.id());
        log.setTargetUserId(review.getReviewerUserId());
        log.setActionCode("REVIEW_MODERATED");
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("reviewId", review.getId());
        metadata.put("contractId", review.getContractId());
        metadata.put("previousStatus", previous.name());
        metadata.put("newStatus", targetStatus.name());
        if (!reason.isEmpty()) metadata.put("reason", reason);
        log.setMetadata(metadata);
        log.setCreatedAt(now);
        audits.saveAndFlush(log);

        if (targetStatus == ReviewStatus.HIDDEN) {
            Notification notice = Notification.create();
            notice.setRecipientUserId(review.getReviewerUserId());
            notice.setEventKey("review-hidden:" + review.getId() + ":" + now.toEpochMilli());
            notice.setNotificationType("REVIEW_MODERATED");
            notice.setTitle("Đánh giá của bạn đã được tạm ẩn");
            notice.setBody("Quản trị viên đã tạm ẩn đánh giá của bạn. Lý do: " + abbreviate(reason, 800));
            notice.setCreatedAt(now);
            notifications.saveAndFlush(notice);
        }
        return targetStatus;
    }

    private RatingAggregateDTO loadTutorSummary(Long tutorId) {
        List<RatingAggregateDTO> rows = jdbc.query("""
                SELECT COALESCE(SUM(CASE WHEN r.rating = 5 THEN 1 ELSE 0 END), 0) AS s5,
                       COALESCE(SUM(CASE WHEN r.rating = 4 THEN 1 ELSE 0 END), 0) AS s4,
                       COALESCE(SUM(CASE WHEN r.rating = 3 THEN 1 ELSE 0 END), 0) AS s3,
                       COALESCE(SUM(CASE WHEN r.rating = 2 THEN 1 ELSE 0 END), 0) AS s2,
                       COALESCE(SUM(CASE WHEN r.rating = 1 THEN 1 ELSE 0 END), 0) AS s1
                FROM reviews r
                JOIN contracts c ON c.id = r.contract_id
                JOIN tutor_profiles tp ON tp.user_id = c.tutor_id
                JOIN user_accounts tu ON tu.id = tp.user_id
                WHERE c.tutor_id = ?
                  AND r.status = 'PUBLISHED'
                  AND tp.review_status = 'APPROVED'
                  AND tu.status = 'ACTIVE'
                  AND tu.email_verified_at IS NOT NULL
                """, (rs, i) -> RatingAggregateDTO.of(
                rs.getLong("s5"),
                rs.getLong("s4"),
                rs.getLong("s3"),
                rs.getLong("s2"),
                rs.getLong("s1")), tutorId);
        return rows.isEmpty() ? RatingAggregateDTO.empty() : rows.get(0);
    }

    private RatingAggregateDTO loadOfferingSummary(Long offeringId) {
        List<RatingAggregateDTO> rows = jdbc.query("""
                SELECT COALESCE(SUM(CASE WHEN r.rating = 5 THEN 1 ELSE 0 END), 0) AS s5,
                       COALESCE(SUM(CASE WHEN r.rating = 4 THEN 1 ELSE 0 END), 0) AS s4,
                       COALESCE(SUM(CASE WHEN r.rating = 3 THEN 1 ELSE 0 END), 0) AS s3,
                       COALESCE(SUM(CASE WHEN r.rating = 2 THEN 1 ELSE 0 END), 0) AS s2,
                       COALESCE(SUM(CASE WHEN r.rating = 1 THEN 1 ELSE 0 END), 0) AS s1
                FROM reviews r
                JOIN contracts c ON c.id = r.contract_id
                JOIN order_items oi ON oi.id = c.order_item_id
                JOIN registration_sources rs ON rs.id = oi.registration_source_id
                JOIN tutor_profiles tp ON tp.user_id = c.tutor_id
                JOIN user_accounts tu ON tu.id = tp.user_id
                WHERE rs.offering_id = ?
                  AND r.status = 'PUBLISHED'
                  AND tp.review_status = 'APPROVED'
                  AND tu.status = 'ACTIVE'
                  AND tu.email_verified_at IS NOT NULL
                """, (rs, i) -> RatingAggregateDTO.of(
                rs.getLong("s5"),
                rs.getLong("s4"),
                rs.getLong("s3"),
                rs.getLong("s2"),
                rs.getLong("s1")), offeringId);
        return rows.isEmpty() ? RatingAggregateDTO.empty() : rows.get(0);
    }

    private String loadCourseTitle(Long contractId) {
        List<String> titles = jdbc.queryForList("""
                SELECT oi.title_snapshot
                FROM contracts c
                JOIN order_items oi ON oi.id = c.order_item_id
                WHERE c.id = ?
                """, String.class, contractId);
        return titles.isEmpty() ? "" : titles.get(0);
    }

    private ReviewItemDTO mapReviewRow(ResultSet rs, int rowNum) throws SQLException {
        LocalDateTime created = rs.getObject("created_at", LocalDateTime.class);
        Instant instant = created == null ? Instant.EPOCH : created.toInstant(ZoneOffset.UTC);
        return new ReviewItemDTO(
                rs.getLong("id"),
                rs.getLong("contract_id"),
                rs.getString("reviewer_name"),
                rs.getInt("rating"),
                rs.getString("comment"),
                rs.getString("course_title"),
                instant,
                ReviewStatus.HIDDEN.name().equals(rs.getString("status")));
    }

    public static String normalizeText(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch == '\r') continue;
            if (Character.isISOControl(ch) && ch != '\n' && ch != '\t') continue;
            sb.append(ch);
        }
        return sb.toString().strip();
    }

    private static String abbreviate(String text, int max) {
        if (text == null) return "";
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }

    private record ContractSummaryRow(Long id, Long learnerId, Long tutorId, String status) {}
}
