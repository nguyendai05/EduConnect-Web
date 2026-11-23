package com.educonnect.review;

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
import com.educonnect.review.dto.RatingAggregateDTO;
import com.educonnect.review.dto.ReviewForm;
import com.educonnect.review.dto.ReviewItemDTO;
import com.educonnect.review.dto.ReviewSectionDTO;
import com.educonnect.review.service.ReviewService;
import com.educonnect.review.web.ReviewController;
import com.educonnect.security.AccountPrincipal;
import com.educonnect.user.UserAccount;
import com.educonnect.user.service.AccountGuard;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** DAI-04 (TC04, A08): kiểm thử đơn vị quy tắc nghiệp vụ đánh giá sau mua và kiểm duyệt. */
class ReviewServiceTest {

    private static AccountPrincipal principal(long id, String role, String name) {
        return new AccountPrincipal(new UserAccount(
                id, role.toLowerCase() + id + "@example.test", "{noop}x", name, "ACTIVE", true, 0L, Set.of(role)));
    }

    private static UserAccount active(long id, String role, String name) {
        return new UserAccount(id, role.toLowerCase() + id + "@example.test", "{noop}x", name, "ACTIVE", true, 0L, Set.of(role));
    }

    private static Contract contractWith(long id, long learnerId, long tutorId, ContractStatus status) {
        Contract contract = spy(Contract.create());
        doReturn(id).when(contract).getId();
        contract.setPublicCode("CTR-TEST-" + id);
        contract.setLearnerId(learnerId);
        contract.setTutorId(tutorId);
        contract.setStatus(status);
        return contract;
    }

    @Test
    void aggregateRatingComputesHalfUpAndHandlesZeroSafely() {
        RatingAggregateDTO empty = RatingAggregateDTO.empty();
        assertFalse(empty.hasReviews());
        assertEquals(0L, empty.totalReviews());
        assertEquals("0,0", empty.formattedAverage());
        assertEquals(0, empty.percentFor(5));
        assertEquals("☆☆☆☆☆", empty.starsVisual());
        assertEquals("Chưa có đánh giá", empty.summaryBadgeText());

        RatingAggregateDTO agg = RatingAggregateDTO.of(4, 1, 1, 0, 0);
        assertTrue(agg.hasReviews());
        assertEquals(6L, agg.totalReviews());
        assertEquals(new BigDecimal("4.5"), agg.averageRating());
        assertEquals("4,5", agg.formattedAverage());
        assertEquals(67, agg.percentFor(5));
        assertEquals(17, agg.percentFor(4));
        assertEquals(17, agg.percentFor(3));
        assertEquals(0, agg.percentFor(2));
        assertEquals("★★★★★", agg.starsVisual());
        assertEquals("4,5 ★ (6 đánh giá)", agg.summaryBadgeText());

        ReviewItemDTO item = new ReviewItemDTO(1L, 10L, "Nguyễn Văn An", 4, "Gia sư giảng dễ hiểu", "Toán 12", Instant.parse("2026-10-20T03:00:00Z"), false);
        assertEquals("NA", item.initials());
        assertEquals("★★★★☆", item.starsVisual());
        assertEquals("4 / 5 sao", item.ratingLabel());

        ReviewSectionDTO sec = new ReviewSectionDTO(agg, List.of(item), 0, 5, 6L);
        assertEquals(2, sec.totalPages());
        assertFalse(sec.hasPrevious());
        assertTrue(sec.hasNext());
    }

    @Test
    void submitCreatesReviewAuditAndNotificationForCompletedOwnedContract() {
        AccountGuard guard = mock(AccountGuard.class);
        ReviewJpaRepository reviews = mock(ReviewJpaRepository.class);
        AuditLogJpaRepository audits = mock(AuditLogJpaRepository.class);
        NotificationJpaRepository notifications = mock(NotificationJpaRepository.class);
        EntityManager em = mock(EntityManager.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);

        AccountPrincipal learner = principal(11L, "LEARNER", "Lê Học Viên");
        when(guard.require(learner, "LEARNER")).thenReturn(active(11L, "LEARNER", "Lê Học Viên"));

        Contract contract = contractWith(50L, 11L, 22L, ContractStatus.COMPLETED);
        when(em.find(Contract.class, 50L, LockModeType.PESSIMISTIC_WRITE)).thenReturn(contract);
        when(reviews.existsByContractId(50L)).thenReturn(false);
        when(jdbc.queryForList(anyString(), eq(String.class), eq(50L))).thenReturn(List.of("Toán 12 ôn thi THPT"));

        ReviewService service = new ReviewService(guard, reviews, audits, notifications, em, jdbc);
        ReviewForm form = new ReviewForm();
        form.setContractId(50L);
        form.setRating(5);
        form.setComment("  Gia sư dạy rất tận tâm, bài tập bám sát đề thi và giải đáp kỹ.  ");

        ReviewItemDTO saved = service.submit(learner, form);

        assertEquals(5, saved.rating());
        assertEquals("Lê Học Viên", saved.reviewerName());
        assertEquals("Toán 12 ôn thi THPT", saved.courseTitle());
        assertFalse(saved.hidden());

        ArgumentCaptor<Review> reviewCaptor = ArgumentCaptor.forClass(Review.class);
        verify(reviews).saveAndFlush(reviewCaptor.capture());
        assertEquals(ReviewStatus.PUBLISHED, reviewCaptor.getValue().getStatus());
        assertEquals(50L, reviewCaptor.getValue().getContractId());
        assertEquals(11L, reviewCaptor.getValue().getReviewerUserId());
        assertEquals((byte) 5, reviewCaptor.getValue().getRating());

        ArgumentCaptor<AuditLog> auditCaptor = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits).saveAndFlush(auditCaptor.capture());
        assertEquals("REVIEW_CREATED", auditCaptor.getValue().getActionCode());
        assertEquals(11L, auditCaptor.getValue().getActorUserId());
        assertEquals(22L, auditCaptor.getValue().getTargetUserId());

        ArgumentCaptor<Notification> noticeCaptor = ArgumentCaptor.forClass(Notification.class);
        verify(notifications).saveAndFlush(noticeCaptor.capture());
        assertEquals(22L, noticeCaptor.getValue().getRecipientUserId());
        assertEquals("review-created:50", noticeCaptor.getValue().getEventKey());
        assertEquals("REVIEW_CREATED", noticeCaptor.getValue().getNotificationType());
    }

    @Test
    void submitRejectsInvalidInputUnauthorizedOwnerIncompleteContractAndDuplicate() {
        AccountGuard guard = mock(AccountGuard.class);
        ReviewJpaRepository reviews = mock(ReviewJpaRepository.class);
        AuditLogJpaRepository audits = mock(AuditLogJpaRepository.class);
        NotificationJpaRepository notifications = mock(NotificationJpaRepository.class);
        EntityManager em = mock(EntityManager.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);

        AccountPrincipal learner = principal(11L, "LEARNER", "Lê Học Viên");
        when(guard.require(learner, "LEARNER")).thenReturn(active(11L, "LEARNER", "Lê Học Viên"));

        ReviewService service = new ReviewService(guard, reviews, audits, notifications, em, jdbc);

        ReviewForm badRating = new ReviewForm();
        badRating.setContractId(50L);
        badRating.setRating(6);
        badRating.setComment("Nhận xét đủ dài hơn mười ký tự");
        ServiceProblem p1 = assertThrows(ServiceProblem.class, () -> service.submit(learner, badRating));
        assertEquals(HttpStatus.BAD_REQUEST, p1.getStatus());

        ReviewForm shortComment = new ReviewForm();
        shortComment.setContractId(50L);
        shortComment.setRating(5);
        shortComment.setComment("Quá ngắn");
        ServiceProblem p2 = assertThrows(ServiceProblem.class, () -> service.submit(learner, shortComment));
        assertEquals(HttpStatus.BAD_REQUEST, p2.getStatus());

        ReviewForm valid = new ReviewForm();
        valid.setContractId(50L);
        valid.setRating(4);
        valid.setComment("Nội dung đánh giá hợp lệ dài hơn mười ký tự.");

        Contract otherOwner = contractWith(50L, 999L, 22L, ContractStatus.COMPLETED);
        Contract activeContract = contractWith(50L, 11L, 22L, ContractStatus.ACTIVE);
        Contract completedContract = contractWith(50L, 11L, 22L, ContractStatus.COMPLETED);

        when(em.find(Contract.class, 50L, LockModeType.PESSIMISTIC_WRITE)).thenReturn(null);
        ServiceProblem notFound = assertThrows(ServiceProblem.class, () -> service.submit(learner, valid));
        assertEquals(HttpStatus.NOT_FOUND, notFound.getStatus());

        when(em.find(Contract.class, 50L, LockModeType.PESSIMISTIC_WRITE)).thenReturn(otherOwner);
        ServiceProblem forbidden = assertThrows(ServiceProblem.class, () -> service.submit(learner, valid));
        assertEquals(HttpStatus.FORBIDDEN, forbidden.getStatus());

        when(em.find(Contract.class, 50L, LockModeType.PESSIMISTIC_WRITE)).thenReturn(activeContract);
        ServiceProblem notCompleted = assertThrows(ServiceProblem.class, () -> service.submit(learner, valid));
        assertEquals(HttpStatus.CONFLICT, notCompleted.getStatus());

        when(em.find(Contract.class, 50L, LockModeType.PESSIMISTIC_WRITE)).thenReturn(completedContract);
        when(reviews.existsByContractId(50L)).thenReturn(true);
        ServiceProblem duplicate = assertThrows(ServiceProblem.class, () -> service.submit(learner, valid));
        assertEquals(HttpStatus.CONFLICT, duplicate.getStatus());

        verify(reviews, never()).saveAndFlush(any());
        verify(audits, never()).saveAndFlush(any());
        verify(notifications, never()).saveAndFlush(any());
    }

    @Test
    void adminModerationValidatesReasonIsIdempotentAndControllerRejectsOpenRedirect() {
        AccountGuard guard = mock(AccountGuard.class);
        ReviewJpaRepository reviews = mock(ReviewJpaRepository.class);
        AuditLogJpaRepository audits = mock(AuditLogJpaRepository.class);
        NotificationJpaRepository notifications = mock(NotificationJpaRepository.class);
        EntityManager em = mock(EntityManager.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);

        AccountPrincipal admin = principal(1L, "ADMIN", "Quản trị viên");
        when(guard.require(admin, "ADMIN")).thenReturn(active(1L, "ADMIN", "Quản trị viên"));

        Review review = spy(Review.create());
        doReturn(77L).when(review).getId();
        review.setContractId(50L);
        review.setReviewerUserId(11L);
        review.setStatus(ReviewStatus.PUBLISHED);
        when(em.find(Review.class, 77L, LockModeType.PESSIMISTIC_WRITE)).thenReturn(review);

        ReviewService service = new ReviewService(guard, reviews, audits, notifications, em, jdbc);

        ServiceProblem shortReason = assertThrows(ServiceProblem.class,
                () -> service.moderate(admin, 77L, ReviewStatus.HIDDEN, "ngắn"));
        assertEquals(HttpStatus.BAD_REQUEST, shortReason.getStatus());

        ReviewStatus result = service.moderate(admin, 77L, ReviewStatus.HIDDEN, "Nội dung chứa ngôn từ không phù hợp quy chuẩn.");
        assertEquals(ReviewStatus.HIDDEN, result);
        verify(reviews, times(1)).saveAndFlush(review);
        verify(audits, times(1)).saveAndFlush(any(AuditLog.class));
        verify(notifications, times(1)).saveAndFlush(any(Notification.class));

        // Gửi lặp cùng trạng thái HIDDEN không ghi thêm nhật ký/thông báo
        ReviewStatus repeat = service.moderate(admin, 77L, ReviewStatus.HIDDEN, "Nội dung chứa ngôn từ không phù hợp quy chuẩn.");
        assertEquals(ReviewStatus.HIDDEN, repeat);
        verify(reviews, times(1)).saveAndFlush(review);
        verify(audits, times(1)).saveAndFlush(any(AuditLog.class));

        // Kiểm tra chặn open redirect trên ReviewController
        assertEquals("/tutor/profile?id=5", ReviewController.safeReturnTo("/tutor/profile?id=5"));
        assertEquals("/catalog/detail?id=9", ReviewController.safeReturnTo("/catalog/detail?id=9"));
        assertEquals("/admin/audit-logs", ReviewController.safeReturnTo("https://evil.example/phish"));
        assertEquals("/admin/audit-logs", ReviewController.safeReturnTo("//evil.example/phish"));
        assertEquals("/admin/audit-logs", ReviewController.safeReturnTo("/auth/login"));
    }

    @Test
    void learnerCanUpdateOwnPublishedReviewWithAuditAndCannotEditHiddenReview() {
        AccountGuard guard = mock(AccountGuard.class);
        ReviewJpaRepository reviews = mock(ReviewJpaRepository.class);
        AuditLogJpaRepository audits = mock(AuditLogJpaRepository.class);
        NotificationJpaRepository notifications = mock(NotificationJpaRepository.class);
        EntityManager em = mock(EntityManager.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);

        AccountPrincipal learner = principal(11L, "LEARNER", "Lê Học Viên");
        when(guard.require(learner, "LEARNER")).thenReturn(active(11L, "LEARNER", "Lê Học Viên"));

        Contract contract = contractWith(50L, 11L, 22L, ContractStatus.COMPLETED);
        Review existing = spy(Review.create());
        doReturn(88L).when(existing).getId();
        existing.setContractId(50L);
        existing.setReviewerUserId(11L);
        existing.setRating((byte) 4);
        existing.setComment("Nhận xét ban đầu khá tốt về khóa học.");
        existing.setStatus(ReviewStatus.PUBLISHED);
        existing.setCreatedAt(Instant.parse("2026-11-20T04:00:00Z"));

        when(em.find(Contract.class, 50L, LockModeType.PESSIMISTIC_WRITE)).thenReturn(contract);
        when(reviews.findByContractId(50L)).thenReturn(java.util.Optional.of(existing));
        when(em.find(Review.class, 88L, LockModeType.PESSIMISTIC_WRITE)).thenReturn(existing);
        when(jdbc.queryForList(anyString(), eq(String.class), eq(50L))).thenReturn(List.of("Toán 12"));

        ReviewService service = new ReviewService(guard, reviews, audits, notifications, em, jdbc);
        ReviewForm updateForm = new ReviewForm();
        updateForm.setContractId(50L);
        updateForm.setRating(5);
        updateForm.setComment("Cập nhật: sau khi ôn tổng kết điểm thi tăng rõ rệt, rất hài lòng!");

        ReviewItemDTO updated = service.update(learner, updateForm);
        assertEquals(5, updated.rating());
        verify(reviews, times(1)).saveAndFlush(existing);

        ArgumentCaptor<AuditLog> auditCaptor = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits, times(1)).saveAndFlush(auditCaptor.capture());
        assertEquals("REVIEW_UPDATED", auditCaptor.getValue().getActionCode());

        // Đánh giá đã bị quản trị tạm ẩn thì học viên không thể tự sửa
        existing.setStatus(ReviewStatus.HIDDEN);
        ServiceProblem hiddenConflict = assertThrows(ServiceProblem.class, () -> service.update(learner, updateForm));
        assertEquals(HttpStatus.CONFLICT, hiddenConflict.getStatus());
    }
}
