package com.educonnect.notification;

import com.educonnect.common.exception.ServiceProblem;
import com.educonnect.notification.dto.NotificationDTO;
import com.educonnect.notification.service.NotificationService;
import com.educonnect.notification.web.NotificationController;
import com.educonnect.security.AccountPrincipal;
import com.educonnect.user.UserAccount;
import com.educonnect.user.service.AccountGuard;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Kiểm thử trung tâm thông báo người dùng và kiểm quyền chủ thông báo. */
class NotificationServiceTest {

    private static AccountPrincipal principal(long id, String role) {
        return new AccountPrincipal(new UserAccount(
                id, "user" + id + "@educonnect.test", "{noop}pw", "Người dùng " + id, "ACTIVE", true, 0L, Set.of(role)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void loadReturnsUnreadCountAndRowsWithRoleAwareLinks() throws Exception {
        AccountGuard guard = mock(AccountGuard.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AccountPrincipal tutor = principal(22L, "TUTOR");
        when(guard.require(tutor, null)).thenReturn(new UserAccount(
                22L, "tutor22@educonnect.test", "{noop}pw", "Gia sư A", "ACTIVE", true, 0L, Set.of("TUTOR")));

        when(jdbc.queryForObject(contains("read_at IS NULL"), eq(Long.class), eq(22L))).thenReturn(2L);
        when(jdbc.queryForObject(startsWith("SELECT COUNT(*) FROM notifications WHERE recipient_user_id = ?"), eq(Long.class), any(Object[].class)))
                .thenReturn(2L);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(inv -> {
            RowMapper<NotificationDTO.Row> mapper = inv.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getLong("id")).thenReturn(90L);
            when(rs.getString("notification_type")).thenReturn("OFFERING_REVIEW");
            when(rs.getString("title")).thenReturn("Khóa học đã được duyệt");
            when(rs.getString("body")).thenReturn("Khóa học Toán 12 đã hiển thị công khai.");
            when(rs.getObject("order_id")).thenReturn(null);
            when(rs.getObject("refund_id")).thenReturn(null);
            when(rs.getObject("report_id")).thenReturn(null);
            when(rs.getObject("read_at", LocalDateTime.class)).thenReturn(null);
            when(rs.getObject("created_at", LocalDateTime.class))
                    .thenReturn(LocalDateTime.ofInstant(Instant.parse("2026-11-22T05:00:00Z"), ZoneOffset.UTC));
            return List.of(mapper.mapRow(rs, 0));
        });

        NotificationService service = new NotificationService(guard, jdbc);
        NotificationDTO dto = service.load(tutor, "all", 0);

        assertEquals(2L, dto.unreadCount());
        assertEquals(1, dto.rows().size());
        NotificationDTO.Row row = dto.rows().get(0);
        assertTrue(row.unread());
        assertEquals("Khóa học", row.typeLabel());
        assertEquals("/tutor/manage", row.targetHref(true, false));
    }

    @Test
    void markReadEnforcesOwnershipAndControllerBlocksExternalRedirect() {
        AccountGuard guard = mock(AccountGuard.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AccountPrincipal learner = principal(11L, "LEARNER");
        when(guard.require(learner, null)).thenReturn(new UserAccount(
                11L, "learner11@educonnect.test", "{noop}pw", "Học viên", "ACTIVE", true, 0L, Set.of("LEARNER")));

        NotificationService service = new NotificationService(guard, jdbc);

        // Thông báo tồn tại nhưng thuộc người khác -> 403 FORBIDDEN
        when(jdbc.update(anyString(), any(Timestamp.class), eq(500L), eq(11L))).thenReturn(0);
        when(jdbc.queryForObject(eq("SELECT COUNT(*) FROM notifications WHERE id = ?"), eq(Integer.class), eq(500L))).thenReturn(1);
        ServiceProblem forbidden = assertThrows(ServiceProblem.class, () -> service.markRead(learner, 500L));
        assertEquals(HttpStatus.FORBIDDEN, forbidden.getStatus());

        // Thông báo của chính mình -> cập nhật thành công và chặn open redirect
        when(jdbc.update(anyString(), any(Timestamp.class), eq(501L), eq(11L))).thenReturn(1);
        NotificationController controller = new NotificationController(service);
        String safeRedirect = controller.markRead(501L, "/job/my-job", "all", 0, learner, new RedirectAttributesModelMap());
        assertEquals("redirect:/job/my-job", safeRedirect);

        String blockedExternal = controller.markRead(501L, "https://attacker.example/steal", "unread", 0, learner, new RedirectAttributesModelMap());
        assertEquals("redirect:/notifications?filter=unread&page=0", blockedExternal);
    }
}
