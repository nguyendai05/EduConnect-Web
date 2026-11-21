package com.educonnect.notification.service;

import com.educonnect.common.exception.ServiceProblem;
import com.educonnect.notification.dto.NotificationDTO;
import com.educonnect.security.AccountPrincipal;
import com.educonnect.user.UserAccount;
import com.educonnect.user.service.AccountGuard;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * Trung tâm thông báo của người dùng (DAI): đọc danh sách thông báo theo chủ tài khoản,
 * đếm thông báo chưa đọc và đánh dấu đã đọc.
 */
@Service
@Profile("db-dev")
@Transactional(readOnly = true)
public class NotificationService {
    public static final int PAGE_SIZE = 12;

    private final AccountGuard guard;
    private final JdbcTemplate jdbc;

    public NotificationService(AccountGuard guard, JdbcTemplate jdbc) {
        this.guard = guard;
        this.jdbc = jdbc;
    }

    public NotificationDTO load(AccountPrincipal principal, String filter, int page) {
        UserAccount user = requireSignedIn(principal);
        String safeFilter = "unread".equalsIgnoreCase(filter) ? "unread" : "all";
        int safePage = Math.max(0, page);

        Long unreadTotal = jdbc.queryForObject(
                "SELECT COUNT(*) FROM notifications WHERE recipient_user_id = ? AND read_at IS NULL",
                Long.class, user.id());
        long unreadCount = unreadTotal == null ? 0L : unreadTotal;

        StringBuilder where = new StringBuilder(" WHERE recipient_user_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(user.id());
        if ("unread".equals(safeFilter)) {
            where.append(" AND read_at IS NULL");
        }

        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM notifications" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(PAGE_SIZE);
        pageArgs.add((long) safePage * PAGE_SIZE);

        List<NotificationDTO.Row> rows = jdbc.query("""
                SELECT id, notification_type, title, body, order_id, refund_id, report_id, read_at, created_at
                FROM notifications
                """ + where + " ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?",
                this::mapRow,
                pageArgs.toArray());

        return new NotificationDTO(safeFilter, rows, safePage, PAGE_SIZE, total == null ? 0L : total, unreadCount);
    }

    public long unreadCount(AccountPrincipal principal) {
        if (principal == null) return 0L;
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM notifications WHERE recipient_user_id = ? AND read_at IS NULL",
                Long.class, principal.getId());
        return count == null ? 0L : count;
    }

    @Transactional
    public void markRead(AccountPrincipal principal, Long notificationId) {
        UserAccount user = requireSignedIn(principal);
        if (notificationId == null || notificationId <= 0) {
            throw ServiceProblem.invalid("Mã thông báo không hợp lệ.");
        }
        int updated = jdbc.update("""
                UPDATE notifications
                   SET read_at = COALESCE(read_at, ?)
                 WHERE id = ? AND recipient_user_id = ?
                """, Timestamp.from(Instant.now()), notificationId, user.id());
        if (updated == 0) {
            Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE id = ?", Integer.class, notificationId);
            if (exists == null || exists == 0) {
                throw ServiceProblem.notFound("Không tìm thấy thông báo.");
            }
            throw ServiceProblem.forbidden("Bạn không có quyền thao tác thông báo này.");
        }
    }

    @Transactional
    public int markAllRead(AccountPrincipal principal) {
        UserAccount user = requireSignedIn(principal);
        return jdbc.update("""
                UPDATE notifications
                   SET read_at = ?
                 WHERE recipient_user_id = ? AND read_at IS NULL
                """, Timestamp.from(Instant.now()), user.id());
    }

    private UserAccount requireSignedIn(AccountPrincipal principal) {
        return guard.require(principal, null);
    }

    private NotificationDTO.Row mapRow(ResultSet rs, int rowNum) throws SQLException {
        LocalDateTime created = rs.getObject("created_at", LocalDateTime.class);
        LocalDateTime read = rs.getObject("read_at", LocalDateTime.class);
        return new NotificationDTO.Row(
                rs.getLong("id"),
                rs.getString("notification_type"),
                rs.getString("title"),
                rs.getString("body"),
                (Long) rs.getObject("order_id"),
                (Long) rs.getObject("refund_id"),
                (Long) rs.getObject("report_id"),
                read == null,
                created == null ? Instant.EPOCH : created.toInstant(ZoneOffset.UTC),
                read == null ? null : read.toInstant(ZoneOffset.UTC));
    }
}
