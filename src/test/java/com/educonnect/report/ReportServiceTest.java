package com.educonnect.report;

import com.educonnect.admin.domain.AuditLog;
import com.educonnect.admin.domain.Report;
import com.educonnect.admin.domain.ReportReason;
import com.educonnect.admin.domain.ReportStatus;
import com.educonnect.admin.repository.AuditLogJpaRepository;
import com.educonnect.admin.repository.ReportEvidenceJpaRepository;
import com.educonnect.admin.repository.ReportJpaRepository;
import com.educonnect.common.exception.ServiceProblem;
import com.educonnect.contract.domain.Contract;
import com.educonnect.contract.domain.ContractStatus;
import com.educonnect.contract.repository.ContractJpaRepository;
import com.educonnect.file.domain.FilePurpose;
import com.educonnect.file.domain.PrivateFile;
import com.educonnect.file.service.PrivateFileService;
import com.educonnect.notification.domain.Notification;
import com.educonnect.notification.repository.NotificationJpaRepository;
import com.educonnect.report.dto.ReportCreateForm;
import com.educonnect.report.dto.ReportDecisionForm;
import com.educonnect.report.dto.ReportDetailDTO;
import com.educonnect.report.dto.ReportQueueDTO;
import com.educonnect.report.service.ReportService;
import com.educonnect.security.AccountPrincipal;
import com.educonnect.user.UserAccount;
import com.educonnect.user.repository.UserAccountJpaRepository;
import com.educonnect.user.service.AccountGuard;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** DAI-05 (TC05, A09): kiểm thử đơn vị nghiệp vụ gửi báo cáo, minh chứng riêng tư và kết luận tranh chấp. */
class ReportServiceTest {

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    private static AccountPrincipal principal(long id, String role, String name) {
        return new AccountPrincipal(new UserAccount(
                id, role.toLowerCase() + id + "@example.test", "{noop}x", name, "ACTIVE", true, 0L, Set.of(role)));
    }

    private static UserAccount userAccount(long id, String role, String name) {
        return new UserAccount(id, role.toLowerCase() + id + "@example.test", "{noop}x", name, "ACTIVE", true, 0L, Set.of(role));
    }

    private static com.educonnect.user.domain.UserAccount domainUser(long id, String name) {
        var acc = spy(com.educonnect.user.domain.UserAccount.create());
        doReturn(id).when(acc).getId();
        acc.setDisplayName(name);
        return acc;
    }

    private static Contract contractWith(long id, long learnerId, long tutorId) {
        Contract contract = spy(Contract.create());
        doReturn(id).when(contract).getId();
        contract.setPublicCode("CTR-" + id);
        contract.setLearnerId(learnerId);
        contract.setTutorId(tutorId);
        contract.setStatus(ContractStatus.ACTIVE);
        return contract;
    }

    private static Report persistedReport(long id, long reporterId, long targetId, ReportStatus status, Long version) {
        Report r = spy(Report.create());
        doReturn(id).when(r).getId();
        doReturn(version).when(r).getVersion();
        r.setPublicCode("RPT-TEST-" + id);
        r.setReporterUserId(reporterId);
        r.setTargetUserId(targetId);
        r.setReasonCode(ReportReason.CONDUCT);
        r.setDescription("Nội dung báo cáo vi phạm mẫu để kiểm thử nghiệp vụ.");
        r.setStatus(status);
        r.setCreatedAt(Instant.now());
        return r;
    }

    private static Fixture newFixture() {
        AccountGuard guard = mock(AccountGuard.class);
        ReportJpaRepository reports = mock(ReportJpaRepository.class);
        ReportEvidenceJpaRepository evidenceRepo = mock(ReportEvidenceJpaRepository.class);
        UserAccountJpaRepository users = mock(UserAccountJpaRepository.class);
        ContractJpaRepository contracts = mock(ContractJpaRepository.class);
        PrivateFileService storage = mock(PrivateFileService.class);
        AuditLogJpaRepository audits = mock(AuditLogJpaRepository.class);
        NotificationJpaRepository notifications = mock(NotificationJpaRepository.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ReportService service = new ReportService(
                guard, reports, evidenceRepo, users, contracts, storage, audits, notifications, jdbc, VALIDATOR);
        return new Fixture(service, guard, reports, evidenceRepo, users, contracts, storage, audits, notifications, jdbc);
    }

    private record Fixture(
            ReportService service,
            AccountGuard guard,
            ReportJpaRepository reports,
            ReportEvidenceJpaRepository evidenceRepo,
            UserAccountJpaRepository users,
            ContractJpaRepository contracts,
            PrivateFileService storage,
            AuditLogJpaRepository audits,
            NotificationJpaRepository notifications,
            JdbcTemplate jdbc) {}

    @Test
    void submitWithContractAutoResolvesTargetStoresEvidenceWritesAuditAndNotification() {
        Fixture f = newFixture();
        AccountPrincipal learnerP = principal(301L, "LEARNER", "Nguyễn Minh Học");
        Contract c6001 = contractWith(6001L, 301L, 201L);
        var tutor201 = domainUser(201L, "Trần Gia Sư");
        when(f.guard.require(learnerP, null)).thenReturn(userAccount(301L, "LEARNER", "Nguyễn Minh Học"));
        when(f.contracts.findById(6001L)).thenReturn(Optional.of(c6001));
        when(f.users.findById(201L)).thenReturn(Optional.of(tutor201));

        when(f.reports.saveAndFlush(any(Report.class))).thenAnswer(inv -> {
            Report r = inv.getArgument(0);
            Report spied = spy(r);
            doReturn(8801L).when(spied).getId();
            doReturn(0L).when(spied).getVersion();
            return spied;
        });

        AtomicLong fileSeq = new AtomicLong(9900L);
        when(f.storage.store(eq(301L), eq(FilePurpose.REPORT_EVIDENCE), any(MultipartFile.class))).thenAnswer(inv -> {
            PrivateFile pf = spy(PrivateFile.create());
            doReturn(fileSeq.incrementAndGet()).when(pf).getId();
            return pf;
        });

        ReportCreateForm form = new ReportCreateForm();
        form.setRelatedContractId(6001L);
        form.setReasonCode("no_show");
        form.setDescription("  Gia sư vắng buổi học hôm thứ Ba nhưng không báo trước.  ");

        List<MultipartFile> uploads = List.of(
                new MockMultipartFile("files", "bang-chung.png", "image/png", new byte[]{(byte) 0x89, 'P', 'N', 'G'}),
                new MockMultipartFile("files", "", "application/octet-stream", new byte[0]));

        ReportService.CreatedReport created = f.service.submit(learnerP, form, uploads);
        assertEquals(8801L, created.id());
        assertTrue(created.publicCode().startsWith("RPT-"));

        verify(f.storage, times(1)).store(eq(301L), eq(FilePurpose.REPORT_EVIDENCE), any());
        verify(f.evidenceRepo, times(1)).saveAndFlush(any());

        ArgumentCaptor<AuditLog> auditCap = ArgumentCaptor.forClass(AuditLog.class);
        verify(f.audits).saveAndFlush(auditCap.capture());
        assertEquals("REPORT_CREATED", auditCap.getValue().getActionCode());
        assertEquals(8801L, auditCap.getValue().getReportId());
        assertEquals(201L, auditCap.getValue().getTargetUserId());

        ArgumentCaptor<Notification> noticeCap = ArgumentCaptor.forClass(Notification.class);
        verify(f.notifications).saveAndFlush(noticeCap.capture());
        assertEquals(301L, noticeCap.getValue().getRecipientUserId());
        assertEquals(8801L, noticeCap.getValue().getReportId());
        assertEquals("REPORT_STATUS", noticeCap.getValue().getNotificationType());
    }

    @Test
    void submitRejectsSelfReportNonParticipantTargetMismatchAndTooManyFiles() {
        Fixture f = newFixture();
        AccountPrincipal learnerP = principal(301L, "LEARNER", "Học viên");
        when(f.guard.require(learnerP, null)).thenReturn(userAccount(301L, "LEARNER", "Học viên"));

        ReportCreateForm selfForm = new ReportCreateForm();
        selfForm.setTargetUserId(301L);
        selfForm.setReasonCode("CONDUCT");
        selfForm.setDescription("Tự báo cáo chính mình không hợp lệ ở bước kiểm tra.");
        assertEquals(400, assertThrows(ServiceProblem.class,
                () -> f.service.submit(learnerP, selfForm, List.of())).getStatus().value());

        Contract c6002 = contractWith(6002L, 302L, 202L);
        when(f.contracts.findById(6002L)).thenReturn(Optional.of(c6002));
        ReportCreateForm outsiderForm = new ReportCreateForm();
        outsiderForm.setRelatedContractId(6002L);
        outsiderForm.setReasonCode("PAYMENT");
        outsiderForm.setDescription("Người ngoài hợp đồng cố tình gắn hợp đồng của người khác.");
        assertEquals(403, assertThrows(ServiceProblem.class,
                () -> f.service.submit(learnerP, outsiderForm, List.of())).getStatus().value());

        Contract c6001 = contractWith(6001L, 301L, 201L);
        when(f.contracts.findById(6001L)).thenReturn(Optional.of(c6001));
        ReportCreateForm mismatchForm = new ReportCreateForm();
        mismatchForm.setRelatedContractId(6001L);
        mismatchForm.setTargetUserId(299L);
        mismatchForm.setReasonCode("CONTENT");
        mismatchForm.setDescription("Gửi sai đối tượng so với gia sư của hợp đồng.");
        assertEquals(400, assertThrows(ServiceProblem.class,
                () -> f.service.submit(learnerP, mismatchForm, List.of())).getStatus().value());

        var tutor201 = domainUser(201L, "Trần Gia Sư");
        when(f.users.findById(201L)).thenReturn(Optional.of(tutor201));
        ReportCreateForm sixFiles = new ReportCreateForm();
        sixFiles.setTargetUserId(201L);
        sixFiles.setReasonCode("OTHER");
        sixFiles.setDescription("Đính kèm vượt quá năm tệp minh chứng cho phép.");
        List<MultipartFile> tooMany = List.of(
                mockPdf("1.pdf"), mockPdf("2.pdf"), mockPdf("3.pdf"),
                mockPdf("4.pdf"), mockPdf("5.pdf"), mockPdf("6.pdf"));
        assertEquals(400, assertThrows(ServiceProblem.class,
                () -> f.service.submit(learnerP, sixFiles, tooMany)).getStatus().value());

        AccountPrincipal adminP = principal(100L, "ADMIN", "Quản trị viên");
        when(f.guard.require(adminP, null)).thenReturn(userAccount(100L, "ADMIN", "Quản trị viên"));
        assertEquals(403, assertThrows(ServiceProblem.class,
                () -> f.service.submit(adminP, selfForm, List.of())).getStatus().value());
    }

    @Test
    void decideEnforcesAdminStateMachineOptimisticLockIdempotencyAndNotifications() {
        Fixture f = newFixture();
        AccountPrincipal adminP = principal(100L, "ADMIN", "Admin Hệ Thống");
        AccountPrincipal learnerP = principal(301L, "LEARNER", "Học viên");
        when(f.guard.require(adminP, "ADMIN")).thenReturn(userAccount(100L, "ADMIN", "Admin Hệ Thống"));
        when(f.guard.require(learnerP, "ADMIN")).thenThrow(ServiceProblem.forbidden("Chỉ quản trị viên mới có quyền."));

        ReportDecisionForm invForm = new ReportDecisionForm();
        invForm.setAction("investigate");
        invForm.setVersion(0L);
        assertEquals(403, assertThrows(ServiceProblem.class,
                () -> f.service.decide(learnerP, 28001L, invForm)).getStatus().value());

        Report openReport = persistedReport(28001L, 301L, 201L, ReportStatus.OPEN, 0L);
        when(f.reports.findLockedById(28001L)).thenReturn(Optional.of(openReport));

        assertEquals(ReportStatus.INVESTIGATING, f.service.decide(adminP, 28001L, invForm));
        assertEquals(ReportStatus.INVESTIGATING, openReport.getStatus());
        assertEquals(100L, openReport.getAssignedAdminId());
        assertNull(openReport.getResolvedAt());
        verify(f.audits).saveAndFlush(argThat(a -> "REPORT_INVESTIGATED".equals(a.getActionCode())));
        verify(f.notifications, times(1)).saveAndFlush(argThat(n -> Long.valueOf(301L).equals(n.getRecipientUserId())));

        // Gửi lặp tiếp nhận xác minh cùng admin -> idempotent, không ghi thêm
        assertEquals(ReportStatus.INVESTIGATING, f.service.decide(adminP, 28001L, invForm));
        verify(f.notifications, times(1)).saveAndFlush(any());

        // Sai version -> 409 Conflict
        ReportDecisionForm staleResolve = new ReportDecisionForm();
        staleResolve.setAction("resolve");
        staleResolve.setVersion(99L);
        staleResolve.setResolution("Đã kiểm tra minh chứng và xác nhận vi phạm.");
        assertEquals(409, assertThrows(ServiceProblem.class,
                () -> f.service.decide(adminP, 28001L, staleResolve)).getStatus().value());

        // Kết luận ngắn < 10 ký tự -> 400
        ReportDecisionForm shortResolve = new ReportDecisionForm();
        shortResolve.setAction("resolve");
        shortResolve.setVersion(0L);
        shortResolve.setResolution("Ngắn");
        assertEquals(400, assertThrows(ServiceProblem.class,
                () -> f.service.decide(adminP, 28001L, shortResolve)).getStatus().value());

        // Kết luận hợp lệ -> RESOLVED, ghi log & báo cả người gửi và người bị báo cáo
        ReportDecisionForm validResolve = new ReportDecisionForm();
        validResolve.setAction("resolve");
        validResolve.setVersion(0L);
        validResolve.setResolution("Đã đối chiếu nhật ký buổi học, xác nhận vi phạm và cảnh cáo.");
        assertEquals(ReportStatus.RESOLVED, f.service.decide(adminP, 28001L, validResolve));
        assertEquals(ReportStatus.RESOLVED, openReport.getStatus());
        assertEquals(100L, openReport.getResolvedBy());
        assertNotNull(openReport.getResolvedAt());
        verify(f.audits).saveAndFlush(argThat(a -> "REPORT_DECIDED".equals(a.getActionCode())));
        verify(f.notifications).saveAndFlush(argThat(n -> Long.valueOf(201L).equals(n.getRecipientUserId())));

        // Idempotent khi bấm kết luận lại đúng cùng nội dung
        assertEquals(ReportStatus.RESOLVED, f.service.decide(adminP, 28001L, validResolve));

        // Đổi sang DISMISSED khi đã có kết luận cuối -> 409 Conflict
        ReportDecisionForm overwriteDismiss = new ReportDecisionForm();
        overwriteDismiss.setAction("dismiss");
        overwriteDismiss.setVersion(0L);
        overwriteDismiss.setResolution("Thử ghi đè quyết định đã chốt trước đó.");
        assertEquals(409, assertThrows(ServiceProblem.class,
                () -> f.service.decide(adminP, 28001L, overwriteDismiss)).getStatus().value());
    }

    @Test
    @SuppressWarnings("unchecked")
    void myReportDetailForbidsNonOwnerAndAdminQueueAcceptsCaseInsensitiveStatus() {
        Fixture f = newFixture();
        AccountPrincipal learnerA = principal(301L, "LEARNER", "Học viên A");
        AccountPrincipal learnerB = principal(302L, "LEARNER", "Học viên B");
        when(f.guard.require(learnerB, null)).thenReturn(userAccount(302L, "LEARNER", "Học viên B"));

        ReportDetailDTO row = new ReportDetailDTO(
                28001L, "REPORT-1", ReportReason.CONTENT, ReportStatus.OPEN, "Mô tả báo cáo",
                301L, "Học viên A", "a@test", "Học viên",
                201L, "Gia sư", "g@test", "Gia sư",
                null, List.of(), null, null, null, null, null, null, 0L, Instant.now());
        when(f.jdbc.query(anyString(), any(RowMapper.class), eq(28001L))).thenReturn(List.of(row));

        assertEquals(403, assertThrows(ServiceProblem.class,
                () -> f.service.myReportDetail(learnerB, 28001L)).getStatus().value());

        AccountPrincipal adminP = principal(100L, "ADMIN", "Admin");
        when(f.guard.require(adminP, "ADMIN")).thenReturn(userAccount(100L, "ADMIN", "Admin"));
        when(f.jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(0L);
        when(f.jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());

        ReportQueueDTO q = f.service.adminQueue(adminP, "open", null, null, 0);
        assertEquals("OPEN", q.status());
        assertEquals(400, assertThrows(ServiceProblem.class,
                () -> f.service.adminQueue(adminP, "bogus", null, null, 0)).getStatus().value());
        assertEquals(400, assertThrows(ServiceProblem.class,
                () -> f.service.adminQueue(adminP, "all", null, "x".repeat(101), 0)).getStatus().value());
        assertNotNull(learnerA);
    }

    private static MultipartFile mockPdf(String name) {
        return new MockMultipartFile("files", name, "application/pdf", "%PDF-1.4\n%%EOF".getBytes());
    }
}
