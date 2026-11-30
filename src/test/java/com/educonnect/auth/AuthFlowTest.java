package com.educonnect.auth;

import com.educonnect.auth.web.AuthPageController;
import com.educonnect.auth.web.RegistrationController;
import com.educonnect.auth.web.EmailVerificationController;
import com.educonnect.security.DatabaseSecurityConfig;
import com.educonnect.security.AccountUserDetailsService;
import com.educonnect.security.SessionAccountFilter;
import com.educonnect.user.UserAccount;
import com.educonnect.user.UserAccountRepository;
import com.educonnect.web.HomePageController;
import com.educonnect.web.PageModelAdvice;
import com.educonnect.job.web.JobPageController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.mock.web.MockHttpSession;

import java.util.Optional;
import java.util.Set;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.hamcrest.Matchers.*;

@WebMvcTest({AuthPageController.class, RegistrationController.class, EmailVerificationController.class,
        HomePageController.class, JobPageController.class,
        com.educonnect.admin.web.AdminManagePageController.class,
        com.educonnect.admin.web.AuditLogsPageController.class,
        com.educonnect.admin.web.DashboardPageController.class,
        com.educonnect.admin.web.ReportPageController.class,
        com.educonnect.contract.web.ContractPageController.class,
        com.educonnect.review.web.ReviewController.class,
        com.educonnect.review.web.ReviewModelAdvice.class,
        com.educonnect.report.web.ReportController.class,
        com.educonnect.report.web.ReportModelAdvice.class})
@ActiveProfiles("db-dev")
@Import({DatabaseSecurityConfig.class, AccountUserDetailsService.class, RegistrationService.class})
class AuthFlowTest {
    @Autowired MockMvc mvc;
    @Autowired PasswordEncoder encoder;
    @MockitoBean UserAccountRepository accounts;
    @MockitoBean EmailVerificationService verification;
    @MockitoBean com.educonnect.job.service.JobService jobService;
    @MockitoBean com.educonnect.tutor.service.TutorDiscoveryService tutorDiscoveryService;
    @MockitoBean com.educonnect.admin.service.AdminManageService adminManageService;
    @MockitoBean com.educonnect.admin.service.OfferingReviewService offeringReviewService;
    @MockitoBean com.educonnect.admin.service.AuditLogService auditLogService;
    @MockitoBean com.educonnect.admin.service.StatisticsService statisticsService;
    @MockitoBean com.educonnect.contract.service.ContractService contractService;
    @MockitoBean com.educonnect.contract.service.ContractLifecycleService contractLifecycleService;
    @MockitoBean com.educonnect.contract.service.ContractSessionService contractSessionService;
    @MockitoBean com.educonnect.contract.service.ContractListService contractListService;
    @MockitoBean com.educonnect.contract.service.ContractDocumentService contractDocumentService;
    @MockitoBean com.educonnect.review.service.ReviewService reviewService;
    @MockitoBean com.educonnect.report.service.ReportService reportService;
    UserAccount learner;

    @BeforeEach void account() {
        learner = new UserAccount(1L, "learner@example.test", encoder.encode("Password!123"),
                "Nguyễn Văn An", "ACTIVE", true, 0L, Set.of("LEARNER"));
        when(accounts.findByEmail("learner@example.test")).thenReturn(Optional.of(learner));
        when(accounts.findById(1L)).thenReturn(Optional.of(learner));
        when(verification.start(any(RegistrationForm.class))).thenReturn("00000000-0000-4000-8000-000000000001");
    }

    @Test void realFormsRenderWithoutFixturesAndRespectContextPath() throws Exception {
        mvc.perform(get("/edu/auth/register").contextPath("/edu"))
                .andExpect(status().isOk()).andExpect(content().string(containsString("action=\"/edu/auth/register\"")))
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andExpect(content().string(not(containsString("/js/preview/"))));
        mvc.perform(get("/auth/login")).andExpect(status().isOk())
                .andExpect(content().string(containsString("type=\"submit\"")));
    }

    @Test void correctPasswordCreatesSessionAndCurrentUser() throws Exception {
        var result = mvc.perform(post("/auth/login").with(csrf())
                        .param("email", "  LEARNER@example.test ").param("password", "Password!123"))
                .andExpect(authenticated().withUsername("learner@example.test"))
                .andExpect(redirectedUrl("/home")).andReturn();
        mvc.perform(get("/auth/login").session((MockHttpSession) result.getRequest().getSession(false)))
                .andExpect(redirectedUrl("/home"));
    }

    @Test void wrongPasswordAndLockedOrDisabledAccountsCannotLogin() throws Exception {
        mvc.perform(post("/auth/login").with(csrf()).param("email", learner.email()).param("password", "wrong"))
                .andExpect(unauthenticated()).andExpect(redirectedUrl("/auth/login?error"));
        for (String status : Set.of("LOCKED", "DISABLED")) {
            when(accounts.findByEmail(learner.email())).thenReturn(Optional.of(new UserAccount(
                    1L, learner.email(), learner.passwordHash(), learner.displayName(), status, true, 0L, learner.roles())));
            mvc.perform(post("/auth/login").with(csrf()).param("email", learner.email()).param("password", "Password!123"))
                    .andExpect(unauthenticated()).andExpect(redirectedUrl("/auth/login?error"));
        }
    }

    @Test void privatePagesRequireAuthenticationAndRoles() throws Exception {
        mvc.perform(get("/account/profile")).andExpect(redirectedUrl("http://localhost/auth/login"));
        mvc.perform(get("/admin/dashboard").with(user("learner").roles("LEARNER"))).andExpect(status().isForbidden());
        mvc.perform(get("/admin/manage").with(user("learner").roles("LEARNER"))).andExpect(status().isForbidden());
        mvc.perform(get("/admin/audit-logs").with(user("learner").roles("LEARNER"))).andExpect(status().isForbidden());
        mvc.perform(get("/tutor/manage").with(user("learner").roles("LEARNER"))).andExpect(status().isForbidden());
        mvc.perform(get("/job/applicants?id=1").with(user("learner").roles("LEARNER"))).andExpect(status().isOk());
        mvc.perform(get("/job/applicants?id=1").with(user("tutor").roles("TUTOR"))).andExpect(status().isForbidden());

        var sampleRow = new com.educonnect.admin.dto.AuditLogDTO.Row(
                42L, 99L, "USR-ADMIN-01", "Quản trị viên", "admin@example.test", "ADMIN",
                "USER_STATUS_CHANGE", "account", null, null, null, null,
                1L, "USR-LEARN-01", "Nguyễn Văn An", "Tài khoản: Nguyễn Văn An", "USR-LEARN-01",
                "/admin/manage?tab=users&q=USR-LEARN-01", "Hoạt động → Tạm khóa · Lý do: Kiểm tra định kỳ",
                "{\n  \"password_hash\" : \"[ĐÃ CHE]\"\n}", java.time.Instant.parse("2026-10-20T03:00:00Z"));
        when(auditLogService.load(any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyInt()))
                .thenReturn(new com.educonnect.admin.dto.AuditLogDTO(
                        "all", "", "all", "all", "", "", "newest",
                        java.util.List.of(sampleRow), 0, 10, 1L, java.util.Map.of("all", 1L, "account", 1L)));
        mvc.perform(get("/admin/audit-logs").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("AUD-0042")))
                .andExpect(content().string(containsString("[ĐÃ CHE]")))
                .andExpect(content().string(not(containsString("/js/preview/"))));

        var validSeries = new com.educonnect.admin.dto.RevenueSeriesDTO(
                "platformFeeReleased", "Phí nền tảng", "đ", "2026-05-01", "2026-10-31",
                false, null, new java.math.BigDecimal("110003"),
                java.util.List.of(new com.educonnect.admin.dto.RevenueSeriesDTO.Point("2026-10-03", "03/10/2026", new java.math.BigDecimal("110003"))),
                java.util.List.of());
        var dashboardDto = new com.educonnect.admin.dto.AdminDashboardDTO(
                "06/11/2026 16:30", "16:30", 1,
                java.util.List.of(new com.educonnect.admin.dto.AdminDashboardDTO.QueueItem(
                        "tutor", "Hồ sơ gia sư", "tutor-verification.svg", 2L, "hồ sơ", "Chờ duyệt", "warning",
                        "Mô tả", "Lý do", true, "/admin/tutor-review-queue?status=pending", "Xem hàng đợi")),
                java.util.List.of(new com.educonnect.admin.dto.AdminDashboardDTO.MetricCard(
                        "users", "Người dùng", "profile.svg", "count", java.math.BigDecimal.TEN, "tài khoản",
                        null, "Tổng số", null, null, "/admin/manage?tab=users", "Xem người dùng")),
                java.util.List.of(new com.educonnect.admin.dto.AdminDashboardDTO.MetricCard(
                        "gmv", "Tổng giải ngân", "payment-copy.svg", "money", new java.math.BigDecimal("100000"), "VND",
                        "success", "Tổng", null, null, "/admin/manage?tab=orders", "Xem đơn")),
                "2026-05-01", "2026-10-31", "platformFeeReleased",
                validSeries,
                java.util.List.of(new com.educonnect.admin.dto.OrderStatusCountDTO("COMPLETED", "Hoàn tất", 5L)),
                java.util.List.of(new com.educonnect.admin.dto.AdminDashboardDTO.EscrowMixItem(
                        "released", "Đã giải ngân", new java.math.BigDecimal("100000"), new java.math.BigDecimal("100000"))),
                new java.math.BigDecimal("100000"),
                java.util.List.of(new com.educonnect.admin.dto.AdminDashboardDTO.IntegrityCheck(
                        "1. Không âm", "Đạt", "success", "Mô tả", "0 bất thường")),
                1,
                java.util.List.of(new com.educonnect.admin.dto.AdminDashboardDTO.ServiceStatus(
                        "Đối soát", "Khớp 100%", "success", true)),
                java.util.List.of(sampleRow),
                "[]", "{}", "[{\"key\":\"COMPLETED\",\"label\":\"Hoàn tất\",\"count\":5}]", "{}");
        when(statisticsService.adminDashboard(any(), any(), any(), any())).thenReturn(dashboardDto);
        mvc.perform(get("/admin/dashboard").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Giải ngân &amp; phí nền tảng theo ngày")))
                .andExpect(content().string(containsString("Cơ cấu trạng thái đơn đăng ký")))
                .andExpect(content().string(not(containsString("/js/preview/"))));

        var adminAccount = new UserAccount(100L, "admin@example.test", learner.passwordHash(),
                "Quản trị viên", "ACTIVE", true, 0L, Set.of("ADMIN"));
        when(accounts.findById(100L)).thenReturn(Optional.of(adminAccount));
        var sampleUser = new com.educonnect.admin.dto.AdminManageDTO.UserRow(
                902L, "USR-902", "Lê Hoàng Đạt", "dat@example.test", Set.of("LEARNER"),
                "ACTIVE", true, null, 0L, java.time.Instant.now());
        when(adminManageService.users(any(), any(), any(), any(), anyInt()))
                .thenReturn(new com.educonnect.admin.dto.AdminManageDTO.PageResult<>(java.util.List.of(sampleUser), 0, 10, 1L));
        mvc.perform(get("/admin/manage").with(user(new com.educonnect.security.AccountPrincipal(adminAccount))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("data-status-form")))
                .andExpect(content().string(containsString("name=\"_csrf\"")));
        mvc.perform(post("/admin/manage/users/902/status").with(csrf())
                        .with(user(new com.educonnect.security.AccountPrincipal(adminAccount)))
                        .param("status", "LOCKED").param("version", "0")
                        .param("reason", "Tạm khóa tài khoản để kiểm tra vi phạm."))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/manage?tab=users&page=0"));
    }

    @Test void a01ExposesOnlyTheFourAgreedCurrentUserFieldsAndNullForGuest() throws Exception {
        mvc.perform(get("/home")).andExpect(status().isOk()).andExpect(model().attributeDoesNotExist("currentUser"));
        var login = mvc.perform(post("/auth/login").with(csrf()).param("email", learner.email())
                .param("password", "Password!123")).andReturn();
        mvc.perform(get("/home").session((MockHttpSession) login.getRequest().getSession(false)))
                .andExpect(status().isOk()).andExpect(model().attribute("currentUser",
                        new PageModelAdvice.CurrentUser(learner.id(), learner.email(), learner.displayName(), "/home")));
        org.junit.jupiter.api.Assertions.assertEquals(Set.of("id", "email", "displayName", "homeUrl"),
                java.util.Arrays.stream(PageModelAdvice.CurrentUser.class.getRecordComponents())
                        .map(java.lang.reflect.RecordComponent::getName).collect(java.util.stream.Collectors.toSet()));
    }

    @Test void registrationStartsEmailVerificationWithoutCreatingAnAccount() throws Exception {
        mvc.perform(registration().param("role", "tutor"))
                .andExpect(redirectedUrl("/auth/verify-email"));
        verify(verification).start(argThat(form -> form.getEmail().equals("new@example.test")
                && form.getName().equals("Nguyễn Văn Mới") && form.getPhone().equals("0912345678")
                && form.getRole().equals("tutor")));
        verify(accounts, never()).createVerified(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test void rejectsInvalidDataAndPrivilegeEscalation() throws Exception {
        mvc.perform(registration().param("role", "admin"))
                .andExpect(status().isOk()).andExpect(model().attributeHasFieldErrors("registrationForm", "role"));
        mvc.perform(post("/auth/register").with(csrf()).param("email", "bad")
                        .param("password", "short").param("confirmPassword", "different"))
                .andExpect(status().isOk()).andExpect(model().attributeHasErrors("registrationForm"))
                .andExpect(content().string(not(containsString("value=\"short\""))));
        verify(accounts, never()).createVerified(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test void duplicateEmailAndMailFailureShowErrors() throws Exception {
        doThrow(new DuplicateKeyException("duplicate")).when(verification).start(any(RegistrationForm.class));
        mvc.perform(registration().param("role", "learner")).andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrors("registrationForm", "email"));
        doThrow(new org.springframework.mail.MailSendException("SMTP unavailable")).when(verification).start(any(RegistrationForm.class));
        mvc.perform(registration().param("role", "learner")).andExpect(status().isOk())
                .andExpect(model().attributeHasErrors("registrationForm"))
                .andExpect(content().string(containsString("Chưa gửi được mã xác minh")));
    }

    @Test void unverifiedAccountCannotLogin() throws Exception {
        when(accounts.findByEmail(learner.email())).thenReturn(Optional.of(new UserAccount(1L, learner.email(),
                learner.passwordHash(), learner.displayName(), "ACTIVE", false, 0L, learner.roles())));
        mvc.perform(post("/auth/login").with(csrf()).param("email", learner.email()).param("password", "Password!123"))
                .andExpect(unauthenticated()).andExpect(redirectedUrl("/auth/login?error"));
    }

    @Test void otpCannotBeVerifiedWithoutItsBrowserSession() throws Exception {
        mvc.perform(post("/auth/verify-email").with(csrf()).param("otp", "123456").param("challenge", "another-browser"))
                .andExpect(redirectedUrl("/auth/register"));
        verify(verification, never()).verify(anyString(), anyString());
    }

    @Test void csrfRequiredForLoginRegistrationAndLogout() throws Exception {
        for (String path : Set.of("/auth/login", "/auth/register", "/auth/logout", "/auth/verify-email", "/auth/verify-email/resend")) {
            mvc.perform(post(path)).andExpect(status().isForbidden());
            mvc.perform(post(path).with(csrf().useInvalidToken())).andExpect(status().isForbidden());
        }
    }

    @Test void oversizedLoginPasswordFailsWithoutServerError() throws Exception {
        mvc.perform(post("/auth/login").with(csrf()).param("email", learner.email())
                        .param("password", "x".repeat(1000)))
                .andExpect(unauthenticated()).andExpect(redirectedUrl("/auth/login?error"));
    }

    @Test void registrationRejectsPasswordThatExceedsBcryptUtf8Limit() throws Exception {
        String password = "đ".repeat(40);
        mvc.perform(post("/auth/register").with(csrf()).param("name", "Nguyễn Văn Mới")
                        .param("email", "new@example.test").param("phone", "0912345678").param("role", "learner")
                        .param("password", password).param("confirmPassword", password))
                .andExpect(status().isOk()).andExpect(model().attributeHasErrors("registrationForm"));
        verify(accounts, never()).createVerified(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test void logoutInvalidatesSessionAndChangedAuthenticationVersionRevokesIt() throws Exception {
        var result = mvc.perform(post("/auth/login").with(csrf()).param("email", learner.email())
                .param("password", "Password!123")).andReturn();
        var session = (MockHttpSession) result.getRequest().getSession(false);
        mvc.perform(post("/auth/logout").session(session).with(csrf()))
                .andExpect(unauthenticated()).andExpect(redirectedUrl("/auth/login?logout"));
        var next = mvc.perform(post("/auth/login").with(csrf()).param("email", learner.email())
                .param("password", "Password!123")).andReturn();
        when(accounts.findById(1L)).thenReturn(Optional.of(new UserAccount(1L, learner.email(),
                learner.passwordHash(), learner.displayName(), "ACTIVE", true, 1L, learner.roles())));
        mvc.perform(get("/account/profile").session((MockHttpSession) next.getRequest().getSession(false)))
                .andExpect(redirectedUrl("/auth/login?expired"));
    }

    @Test void reviewEndpointsEnforceRoleIsolationAndCsrf() throws Exception {
        var tutor = new UserAccount(2L, "tutor@example.test", learner.passwordHash(),
                "Trần Gia Sư", "ACTIVE", true, 0L, Set.of("TUTOR"));
        var admin = new UserAccount(3L, "admin@example.test", learner.passwordHash(),
                "Quản trị viên", "ACTIVE", true, 0L, Set.of("ADMIN"));
        when(accounts.findById(2L)).thenReturn(Optional.of(tutor));
        when(accounts.findById(3L)).thenReturn(Optional.of(admin));
        when(reviewService.submit(any(), any())).thenReturn(new com.educonnect.review.dto.ReviewItemDTO(
                1L, 10L, learner.displayName(), 5, "Gia sư giảng dạy rất tận tâm và rõ ràng.", "Toán 12",
                java.time.Instant.now(), false));
        when(reviewService.moderate(any(), eq(1L), any(), anyString()))
                .thenReturn(com.educonnect.lesson.domain.ReviewStatus.HIDDEN);

        var sampleDetail = new com.educonnect.contract.dto.ContractDetailDTO(
                6017L, "CONTRACT-6017", "ORD-5017", "Lớp nhóm Vật lý 14",
                "Nguyễn Văn A", "Trần Quốc Huy", "Lớp nhóm", new java.math.BigDecimal("290005"),
                (short) 5, 1, new java.math.BigDecimal("1450025"), "Điều khoản 14", "Đã hoàn thành",
                java.time.Instant.now(), java.time.Instant.now(), java.time.Instant.now(),
                false, false, java.util.List.of(), false,
                new com.educonnect.contract.dto.ContractDetailDTO.MoneyDTO(
                        new java.math.BigDecimal("10"), new java.math.BigDecimal("145000"),
                        new java.math.BigDecimal("1305025"), new java.math.BigDecimal("1305025"),
                        java.math.BigDecimal.ZERO, new java.math.BigDecimal("1450025"),
                        java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO, 5, 5),
                java.util.List.of(new com.educonnect.contract.dto.ContractDetailDTO.ActivityDTO(
                        java.time.Instant.now(), "Hợp đồng hoàn thành")));
        when(contractService.detail(any(), eq(6017L))).thenReturn(sampleDetail);
        when(reviewService.contractState(any(), eq(6017L))).thenReturn(
                new com.educonnect.review.dto.ContractReviewStateDTO(6017L, true, true, true, null, null));
        mvc.perform(get("/contract/student-detail?contract=6017")
                        .with(user(new com.educonnect.security.AccountPrincipal(learner))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("CONTRACT-6017")))
                .andExpect(content().string(containsString("Đánh giá sau khóa học")))
                .andExpect(content().string(containsString("Gửi đánh giá")));

        mvc.perform(post("/reviews/submit").with(csrf()).with(user(new com.educonnect.security.AccountPrincipal(learner)))
                        .param("contractId", "10").param("rating", "5")
                        .param("comment", "Gia sư giảng dạy rất tận tâm và rõ ràng."))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/contract/student-detail?contract=10#review-section"));

        mvc.perform(post("/reviews/submit").with(csrf()).with(user(new com.educonnect.security.AccountPrincipal(tutor)))
                        .param("contractId", "10").param("rating", "5")
                        .param("comment", "Gia sư tự gửi đánh giá không hợp lệ."))
                .andExpect(status().isForbidden());

        mvc.perform(post("/admin/reviews/1/moderate").with(csrf()).with(user(new com.educonnect.security.AccountPrincipal(learner)))
                        .param("action", "hide").param("reason", "Lý do không được phép thực hiện"))
                .andExpect(status().isForbidden());

        mvc.perform(post("/admin/reviews/1/moderate").with(csrf()).with(user(new com.educonnect.security.AccountPrincipal(admin)))
                        .param("action", "hide").param("reason", "Nội dung vi phạm tiêu chuẩn cộng đồng.")
                        .param("returnTo", "/tutor/profile?id=2"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/tutor/profile?id=2"));
    }

    @Test void reportEndpointsEnforceRoleIsolationCsrfAndRenderServerData() throws Exception {
        var admin = new UserAccount(3L, "admin@example.test", learner.passwordHash(),
                "Quản trị viên", "ACTIVE", true, 0L, Set.of("ADMIN"));
        when(accounts.findById(3L)).thenReturn(Optional.of(admin));

        mvc.perform(get("/reports")).andExpect(redirectedUrl("http://localhost/auth/login"));
        mvc.perform(get("/admin/reports").with(user(new com.educonnect.security.AccountPrincipal(learner))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/reports").with(user(new com.educonnect.security.AccountPrincipal(admin))))
                .andExpect(status().isForbidden());

        var queueRow = new com.educonnect.report.dto.ReportQueueDTO.Row(
                28001L, "REPORT-1", com.educonnect.admin.domain.ReportReason.CONTENT,
                com.educonnect.admin.domain.ReportStatus.OPEN, "Học liệu không khớp mô tả ban đầu.",
                1L, learner.displayName(), learner.email(), 2L, "Trần Gia Sư", "tutor@example.test",
                6001L, "CONTRACT-6001", null, 1, java.time.Instant.now(), null);
        when(reportService.adminQueue(any(), any(), any(), any(), anyInt()))
                .thenReturn(new com.educonnect.report.dto.ReportQueueDTO(
                        java.util.List.of(queueRow), 0, 10, 1L,
                        java.util.Map.of(com.educonnect.admin.domain.ReportStatus.OPEN, 1L),
                        1L, "all", "", ""));

        mvc.perform(get("/admin/reports").with(user(new com.educonnect.security.AccountPrincipal(admin))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("REPORT-1")))
                .andExpect(content().string(not(containsString("/js/preview/"))));

        var detailDto = new com.educonnect.report.dto.ReportDetailDTO(
                28001L, "REPORT-1", com.educonnect.admin.domain.ReportReason.CONTENT,
                com.educonnect.admin.domain.ReportStatus.OPEN, "Học liệu không khớp mô tả ban đầu.",
                1L, learner.displayName(), learner.email(), "Học viên",
                2L, "Trần Gia Sư", "tutor@example.test", "Gia sư",
                null, java.util.List.of(), null, null, null, null, null, null, 0L, java.time.Instant.now());
        when(reportService.adminDetail(any(), eq("28001"))).thenReturn(detailDto);
        when(reportService.decide(any(), eq(28001L), any())).thenReturn(com.educonnect.admin.domain.ReportStatus.RESOLVED);

        mvc.perform(get("/admin/report-detail?id=28001").with(user(new com.educonnect.security.AccountPrincipal(admin))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("REPORT-1")))
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andExpect(content().string(not(containsString("/js/preview/"))));

        mvc.perform(post("/admin/report-detail?id=28001")
                        .with(user(new com.educonnect.security.AccountPrincipal(admin)))
                        .param("action", "resolve").param("version", "0")
                        .param("resolution", "Thiếu CSRF token nên phải bị chặn."))
                .andExpect(status().isForbidden());

        mvc.perform(post("/admin/report-detail?id=28001").with(csrf())
                        .with(user(new com.educonnect.security.AccountPrincipal(admin)))
                        .param("action", "resolve").param("version", "0")
                        .param("resolution", "Đã kiểm tra minh chứng và xác nhận kết luận."))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/report-detail?id=28001"));

        when(reportService.myReports(any(), anyInt()))
                .thenReturn(new com.educonnect.report.dto.MyReportsDTO(java.util.List.of(), 0, 10, 0L, java.util.List.of()));
        mvc.perform(get("/reports").with(user(new com.educonnect.security.AccountPrincipal(learner))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Báo cáo đã gửi")));

        when(reportService.submit(any(), any(), any()))
                .thenReturn(new com.educonnect.report.service.ReportService.CreatedReport(28099L, "RPT-NEW-01"));
        var pdf = new org.springframework.mock.web.MockMultipartFile(
                "files", "evidence.pdf", "application/pdf", "%PDF-1.4\n%%EOF".getBytes());
        mvc.perform(multipart("/reports/submit").file(pdf)
                        .with(user(new com.educonnect.security.AccountPrincipal(learner)))
                        .param("targetUserId", "2").param("reasonCode", "CONDUCT")
                        .param("description", "Thử gửi báo cáo thiếu CSRF nên phải bị chặn."))
                .andExpect(status().isForbidden());

        mvc.perform(multipart("/reports/submit").file(pdf).with(csrf())
                        .with(user(new com.educonnect.security.AccountPrincipal(learner)))
                        .param("targetUserId", "2").param("reasonCode", "CONDUCT")
                        .param("description", "Gia sư đến muộn nhiều buổi và không báo trước."))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/reports/detail?id=28099"));
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder registration() {
        return post("/auth/register").with(csrf()).param("name", " Nguyễn Văn Mới ")
                .param("email", " NEW@example.test ").param("phone", "0912 345 678")
                .param("password", "Password!123").param("confirmPassword", "Password!123");
    }
}
