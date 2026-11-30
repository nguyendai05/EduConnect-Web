package com.educonnect.moderation;

import com.educonnect.admin.domain.AuditLog;
import com.educonnect.admin.repository.AuditLogJpaRepository;
import com.educonnect.admin.service.OfferingReviewService;
import com.educonnect.admin.service.TutorReviewService;
import com.educonnect.job.dto.JobReviewRequest;
import com.educonnect.job.service.JobReviewService;
import com.educonnect.moderation.client.AiModerationClient;
import com.educonnect.moderation.config.ModerationProperties;
import com.educonnect.moderation.domain.ModerationLabel;
import com.educonnect.moderation.domain.ModerationTargetType;
import com.educonnect.moderation.domain.ModerationTriageGroup;
import com.educonnect.moderation.dto.BulkApproveResultDTO;
import com.educonnect.moderation.dto.ModerationBadgeDTO;
import com.educonnect.moderation.repository.AiModerationRepository;
import com.educonnect.moderation.repository.AiModerationRepository.StoredResult;
import com.educonnect.moderation.service.ModerationService;
import com.educonnect.security.AccountPrincipal;
import com.educonnect.user.UserAccount;
import com.educonnect.user.service.AccountGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** BS01: Kiểm thử đơn vị đối chiếu phiên bản kết quả AI, fallback ngoại tuyến và duyệt nhanh human-in-the-loop. */
class ModerationServiceTest {
    private AccountGuard guard;
    private JdbcTemplate jdbc;
    private AiModerationRepository repo;
    private AiModerationClient client;
    private ModerationProperties props;
    private JobReviewService jobReviewService;
    private OfferingReviewService offeringReviewService;
    private TutorReviewService tutorReviewService;
    private AuditLogJpaRepository audits;
    private ModerationService service;
    private AccountPrincipal admin;

    @BeforeEach
    void setUp() {
        guard = mock(AccountGuard.class);
        jdbc = mock(JdbcTemplate.class);
        repo = mock(AiModerationRepository.class);
        client = mock(AiModerationClient.class);
        props = new ModerationProperties();
        jobReviewService = mock(JobReviewService.class);
        offeringReviewService = mock(OfferingReviewService.class);
        tutorReviewService = mock(TutorReviewService.class);
        audits = mock(AuditLogJpaRepository.class);

        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());

        admin = new AccountPrincipal(new UserAccount(
                1L, "admin@educonnect.test", "{noop}pw", "Quản trị viên", "ACTIVE", true, 0L, Set.of("ADMIN")));
        when(guard.require(admin, "ADMIN")).thenReturn(new UserAccount(
                1L, "admin@educonnect.test", "{noop}pw", "Quản trị viên", "ACTIVE", true, 0L, Set.of("ADMIN")));

        service = new ModerationService(
                guard, jdbc, repo, client, props,
                jobReviewService, offeringReviewService, tutorReviewService, audits, txManager);
    }

    @Test
    void versionMismatchAutomaticallyDowngradesSafeResultToUnanalyzed() throws Exception {
        doAnswer(inv -> {
            RowCallbackHandler handler = inv.getArgument(1);
            ResultSet rs1 = mock(ResultSet.class);
            when(rs1.getLong("id")).thenReturn(101L);
            when(rs1.getLong("learner_id")).thenReturn(11L);
            when(rs1.getLong("version")).thenReturn(2L);
            when(rs1.getString("status")).thenReturn("PENDING");
            when(rs1.getString("title")).thenReturn("Tìm gia sư Toán 10");
            when(rs1.getString("description")).thenReturn("Học 2 buổi tối mỗi tuần.");
            handler.processRow(rs1);

            ResultSet rs2 = mock(ResultSet.class);
            when(rs2.getLong("id")).thenReturn(102L);
            when(rs2.getLong("learner_id")).thenReturn(12L);
            when(rs2.getLong("version")).thenReturn(4L); // học viên vừa sửa lên v4
            when(rs2.getString("status")).thenReturn("PENDING");
            when(rs2.getString("title")).thenReturn("Tìm gia sư Lý 11");
            when(rs2.getString("description")).thenReturn("Liên hệ riêng ngoài sàn.");
            handler.processRow(rs2);
            return null;
        }).when(jdbc).query(anyString(), any(RowCallbackHandler.class), any(Object[].class));

        StoredResult freshSafe = new StoredResult(
                1L, ModerationTargetType.JOB_POST, 101L, 2L, "h1", "ANALYZED",
                ModerationTriageGroup.SAFE_TO_APPROVE, ModerationLabel.CLEAN,
                new BigDecimal("0.96200"), new BigDecimal("0.01800"), new BigDecimal("0.02000"),
                null, "Nội dung hợp lệ", null, "phobert-base-v1", 32, Instant.now());

        // Bản ghi 102 chỉ mới quét ở v3 nhưng thực thể đã lên v4 -> phải hạ về UNANALYZED!
        StoredResult staleSafe = new StoredResult(
                2L, ModerationTargetType.JOB_POST, 102L, 3L, "h2", "ANALYZED",
                ModerationTriageGroup.SAFE_TO_APPROVE, ModerationLabel.CLEAN,
                new BigDecimal("0.95000"), new BigDecimal("0.02000"), new BigDecimal("0.03000"),
                null, "Nội dung hợp lệ", null, "phobert-base-v1", 28, Instant.now());

        when(repo.findByTargets(eq(ModerationTargetType.JOB_POST), anyCollection()))
                .thenReturn(Map.of(101L, freshSafe, 102L, staleSafe));

        var queueAi = service.loadQueueBadges(admin, ModerationTargetType.JOB_POST, List.of(101L, 102L), true);

        ModerationBadgeDTO b101 = queueAi.badges().get(101L);
        assertEquals(ModerationTriageGroup.SAFE_TO_APPROVE, b101.triageGroup());
        assertTrue(b101.eligibleForBulkApprove());
        assertEquals("96,2%", b101.topConfidenceText());

        ModerationBadgeDTO b102 = queueAi.badges().get(102L);
        assertEquals(ModerationTriageGroup.UNANALYZED, b102.triageGroup());
        assertTrue(b102.staleVersion());
        assertFalse(b102.eligibleForBulkApprove());

        assertEquals(1, queueAi.summary().safeCount());
        assertEquals(1, queueAi.summary().unanalyzedCount());
        assertEquals(1, queueAi.summary().bulkEligibleCount());
    }

    @Test
    void recheckGracefullyDegradesToUnanalyzedWhenAiServiceOffline() throws Exception {
        doAnswer(inv -> {
            RowCallbackHandler handler = inv.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getLong("id")).thenReturn(55L);
            when(rs.getLong("learner_id")).thenReturn(11L);
            when(rs.getLong("version")).thenReturn(0L);
            when(rs.getString("status")).thenReturn("PENDING");
            when(rs.getString("title")).thenReturn("Tìm gia sư Hóa 9");
            when(rs.getString("description")).thenReturn("Cần học tối Thứ 3 và Thứ 6.");
            handler.processRow(rs);
            return null;
        }).when(jdbc).query(anyString(), any(RowCallbackHandler.class), any(Object[].class));

        when(client.predict(eq(ModerationTargetType.JOB_POST), eq(55L), eq(0L), anyString(), anyString(), anyString(), eq(true)))
                .thenReturn(AiModerationClient.Prediction.failure("Timeout"));

        ModerationBadgeDTO badge = service.recheckOne(admin, ModerationTargetType.JOB_POST, 55L);

        assertEquals(ModerationTriageGroup.UNANALYZED, badge.triageGroup());
        assertFalse(badge.versionFresh());
        assertFalse(badge.eligibleForBulkApprove());

        ArgumentCaptor<StoredResult> captor = ArgumentCaptor.forClass(StoredResult.class);
        verify(repo).upsert(captor.capture());
        assertEquals("FAILED", captor.getValue().status());
    }

    @Test
    void bulkApproveApprovesOnlyFreshSafeItemsAndSkipsFlaggedOrStaleItems() throws Exception {
        StoredResult okItem = new StoredResult(
                10L, ModerationTargetType.JOB_POST, 201L, 1L, "h201", "ANALYZED",
                ModerationTriageGroup.SAFE_TO_APPROVE, ModerationLabel.CLEAN,
                new BigDecimal("0.94000"), new BigDecimal("0.03000"), new BigDecimal("0.03000"),
                null, "Hợp lệ", null, "phobert-base-v1", 25, Instant.now());

        StoredResult flaggedItem = new StoredResult(
                11L, ModerationTargetType.JOB_POST, 202L, 1L, "h202", "ANALYZED",
                ModerationTriageGroup.VIOLATION_SUSPECTED, ModerationLabel.POLICY_VIOLATION,
                new BigDecimal("0.05000"), new BigDecimal("0.05000"), new BigDecimal("0.90000"),
                "RULE_PHONE_CONTACT", "Có SĐT", "Gỡ SĐT", "phobert-base-v1", 10, Instant.now());

        StoredResult staleItem = new StoredResult(
                12L, ModerationTargetType.JOB_POST, 203L, 0L, "h203", "ANALYZED",
                ModerationTriageGroup.SAFE_TO_APPROVE, ModerationLabel.CLEAN,
                new BigDecimal("0.91000"), new BigDecimal("0.04000"), new BigDecimal("0.05000"),
                null, "Hợp lệ", null, "phobert-base-v1", 20, Instant.now());

        when(repo.findByTargets(eq(ModerationTargetType.JOB_POST), anyCollection()))
                .thenReturn(Map.of(201L, okItem, 202L, flaggedItem, 203L, staleItem));

        doAnswer(inv -> {
            RowCallbackHandler handler = inv.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getLong("id")).thenReturn(201L);
            when(rs.getLong("learner_id")).thenReturn(15L);
            when(rs.getLong("version")).thenReturn(1L);
            when(rs.getString("status")).thenReturn("PENDING");
            when(rs.getString("title")).thenReturn("Tìm gia sư Tiếng Anh 8");
            when(rs.getString("description")).thenReturn("Học đều đặn 2 buổi/tuần.");
            handler.processRow(rs);
            return null;
        }).when(jdbc).query(anyString(), any(RowCallbackHandler.class), any(Object[].class));

        BulkApproveResultDTO res = service.bulkApprove(
                admin,
                ModerationTargetType.JOB_POST,
                List.of("201:1", "202:1", "203:2"));

        assertEquals(3, res.requestedCount());
        assertEquals(1, res.approvedCount());
        assertEquals(2, res.skippedCount());

        ArgumentCaptor<JobReviewRequest> reqCaptor = ArgumentCaptor.forClass(JobReviewRequest.class);
        verify(jobReviewService, times(1)).review(eq(admin), eq(201L), reqCaptor.capture());
        assertEquals("approve", reqCaptor.getValue().getAction());
        assertEquals(1L, reqCaptor.getValue().getVersion());
        verify(jobReviewService, never()).review(eq(admin), eq(202L), any());
        verify(jobReviewService, never()).review(eq(admin), eq(203L), any());

        ArgumentCaptor<AuditLog> auditCaptor = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits, times(1)).saveAndFlush(auditCaptor.capture());
        assertEquals("AI_BULK_APPROVE", auditCaptor.getValue().getActionCode());
    }
}
