package com.educonnect.admin;

import com.educonnect.admin.domain.AuditLog;
import com.educonnect.admin.dto.AccountStatusForm;
import com.educonnect.admin.repository.AuditLogJpaRepository;
import com.educonnect.admin.service.AccountStatusMailSender;
import com.educonnect.admin.service.AdminManageService;
import com.educonnect.security.AccountPrincipal;
import com.educonnect.user.UserAccount;
import com.educonnect.user.domain.AccountStatus;
import com.educonnect.user.repository.UserAccountJpaRepository;
import com.educonnect.user.service.AccountGuard;
import jakarta.mail.BodyPart;
import jakarta.mail.Multipart;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AccountStatusMailAndManageTest {

    @Mock JavaMailSender javaMailSender;
    @Mock AccountGuard guard;
    @Mock JdbcTemplate jdbc;
    @Mock UserAccountJpaRepository userRepo;
    @Mock AuditLogJpaRepository auditRepo;

    private Validator validator;
    private AccountStatusMailSender statusMailSender;
    private AdminManageService manageService;

    @BeforeEach
    void setUp() {
        validator = Validation.buildDefaultValidatorFactory().getValidator();
        statusMailSender = new AccountStatusMailSender(
                javaMailSender,
                "EduConnect <noreply@educonnect.vn>",
                "hotro@educonnect.vn",
                "https://educonnect.vn"
        );
        manageService = new AdminManageService(guard, jdbc, userRepo, auditRepo, validator, statusMailSender);
    }

    private AccountPrincipal adminPrincipal() {
        UserAccount admin = new UserAccount(1L, "admin@educonnect.test", "{bcrypt}x", "Admin", "ACTIVE", true, 0L, Set.of("ADMIN"));
        lenient().when(guard.require(any(), eq("ADMIN"))).thenReturn(admin);
        return new AccountPrincipal(admin);
    }

    private com.educonnect.user.domain.UserAccount targetEntity(Long id, String code, String name, String email, AccountStatus status, long version) {
        var entity = com.educonnect.user.domain.UserAccount.create();
        ReflectionTestUtils.setField(entity, "id", id);
        ReflectionTestUtils.setField(entity, "version", version);
        entity.setPublicCode(code);
        entity.setDisplayName(name);
        entity.setEmail(email);
        entity.setStatus(status);
        entity.setAuthenticationVersion(2L);
        entity.setCreatedAt(Instant.parse("2026-10-01T00:00:00Z"));
        entity.setUpdatedAt(Instant.parse("2026-10-01T00:00:00Z"));
        return entity;
    }

    private static String extractAllText(Object content) throws Exception {
        if (content instanceof String s) {
            return s;
        }
        if (content instanceof Multipart mp) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < mp.getCount(); i++) {
                BodyPart part = mp.getBodyPart(i);
                sb.append(extractAllText(part.getContent())).append("\n");
            }
            return sb.toString();
        }
        return String.valueOf(content);
    }

    @Test
    void lockAccountRevokesSessionAndSendsEmailWithReasonAndSupportContact() throws Exception {
        MimeMessage mime = new MimeMessage(Session.getInstance(new Properties()));
        when(javaMailSender.createMimeMessage()).thenReturn(mime);

        var target = targetEntity(42L, "USR-0042", "Nguyễn Văn Học", "hocvien@gmail.com", AccountStatus.ACTIVE, 3L);
        when(userRepo.findLockedById(42L)).thenReturn(Optional.of(target));
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq(42L))).thenReturn(0);

        AccountStatusForm form = new AccountStatusForm();
        form.setStatus("LOCKED");
        form.setReason("Phát hiện đăng tải thông tin liên hệ trái quy định nhiều lần.");
        form.setVersion(3L);

        var result = manageService.changeStatus(adminPrincipal(), 42L, form);

        assertTrue(result.changed());
        assertEquals(AccountStatus.LOCKED, result.target());
        assertEquals(AccountStatusMailSender.Outcome.SENT, result.mailOutcome());
        assertEquals(AccountStatus.LOCKED, target.getStatus());
        assertEquals(3L, target.getAuthenticationVersion());

        verify(javaMailSender).send(mime);
        assertEquals("EduConnect - Thông báo tạm khóa tài khoản (USR-0042)", mime.getSubject());
        assertEquals("hocvien@gmail.com", mime.getAllRecipients()[0].toString());
        assertEquals("hotro@educonnect.vn", mime.getReplyTo()[0].toString());
        assertNotNull(mime.getHeader("Resend-Idempotency-Key"));

        String body = extractAllText(mime.getContent());
        assertTrue(body.contains("Nguyễn Văn Học"));
        assertTrue(body.contains("USR-0042"));
        assertTrue(body.contains("Phát hiện đăng tải thông tin liên hệ trái quy định nhiều lần."));
        assertTrue(body.contains("hotro@educonnect.vn"));

        ArgumentCaptor<AuditLog> auditCaptor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditRepo).saveAndFlush(auditCaptor.capture());
        assertEquals("SENT", auditCaptor.getValue().getMetadata().get("emailNotice"));
    }

    @Test
    void disableAccountSendsDisableEmailWithSupportGuidance() throws Exception {
        MimeMessage mime = new MimeMessage(Session.getInstance(new Properties()));
        when(javaMailSender.createMimeMessage()).thenReturn(mime);

        var target = targetEntity(55L, "USR-0055", "Trần Gia Sư", "giasu@gmail.com", AccountStatus.ACTIVE, 1L);
        when(userRepo.findLockedById(55L)).thenReturn(Optional.of(target));
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq(55L))).thenReturn(0);

        AccountStatusForm form = new AccountStatusForm();
        form.setStatus("DISABLED");
        form.setReason("Vi phạm nghiêm trọng điều khoản sử dụng và giả mạo chứng chỉ.");
        form.setVersion(1L);

        var result = manageService.changeStatus(adminPrincipal(), 55L, form);

        assertTrue(result.changed());
        assertEquals(AccountStatus.DISABLED, result.target());
        assertEquals(AccountStatusMailSender.Outcome.SENT, result.mailOutcome());
        assertEquals("EduConnect - Thông báo vô hiệu hóa tài khoản (USR-0055)", mime.getSubject());

        String body = extractAllText(mime.getContent());
        assertTrue(body.contains("Vô hiệu hóa") || body.contains("VÔ HIỆU HÓA"));
        assertTrue(body.contains("Vi phạm nghiêm trọng điều khoản sử dụng và giả mạo chứng chỉ."));
        assertTrue(body.contains("hotro@educonnect.vn"));
    }

    @Test
    void smtpFailureDoesNotRollbackAccountLockAndRecordsFailedMailStatus() {
        MimeMessage mime = new MimeMessage(Session.getInstance(new Properties()));
        when(javaMailSender.createMimeMessage()).thenReturn(mime);
        doThrow(new MailSendException("Recipient rejected by sandbox")).when(javaMailSender).send(any(MimeMessage.class));

        var target = targetEntity(77L, "USR-0077", "Demo User", "demo@example.test", AccountStatus.ACTIVE, 0L);
        when(userRepo.findLockedById(77L)).thenReturn(Optional.of(target));
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq(77L))).thenReturn(0);

        AccountStatusForm form = new AccountStatusForm();
        form.setStatus("LOCKED");
        form.setReason("Tạm khóa tài khoản thử nghiệm để kiểm tra xử lý lỗi SMTP.");
        form.setVersion(0L);

        var result = manageService.changeStatus(adminPrincipal(), 77L, form);

        assertTrue(result.changed());
        assertEquals(AccountStatus.LOCKED, target.getStatus());
        assertEquals(AccountStatusMailSender.Outcome.FAILED, result.mailOutcome());

        ArgumentCaptor<AuditLog> auditCaptor = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditRepo).saveAndFlush(auditCaptor.capture());
        assertEquals("FAILED", auditCaptor.getValue().getMetadata().get("emailNotice"));
    }
}
