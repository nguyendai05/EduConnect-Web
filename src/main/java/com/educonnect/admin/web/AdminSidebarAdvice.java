package com.educonnect.admin.web;

import com.educonnect.security.AccountPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Nạp số lượng chờ xử lý thật từ CSDL cho thanh điều hướng quản trị (sidebar-admin)
 * trên toàn bộ các trang /admin/*. Dùng ObjectProvider để tương thích lát cắt @WebMvcTest không nạp DataSource.
 */
@ControllerAdvice
@Profile("db-dev")
public class AdminSidebarAdvice {
    private static final Logger log = LoggerFactory.getLogger(AdminSidebarAdvice.class);
    private final ObjectProvider<JdbcTemplate> jdbcProvider;

    public AdminSidebarAdvice(ObjectProvider<JdbcTemplate> jdbcProvider) {
        this.jdbcProvider = jdbcProvider;
    }

    @ModelAttribute
    void populateAdminCounts(Model model,
                             @AuthenticationPrincipal AccountPrincipal principal,
                             HttpServletRequest request) {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc == null || principal == null || request == null) return;
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (!path.startsWith("/admin/")) return;
        boolean isAdmin = principal.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
        if (!isAdmin) return;

        try {
            Map<String, Long> counts = jdbc.query("""
                    SELECT
                        (SELECT COUNT(*) FROM tutor_profiles WHERE review_status = 'PENDING') AS tutors_pending,
                        (SELECT COUNT(*) FROM job_posts WHERE status = 'PENDING') AS jobs_pending,
                        (SELECT COUNT(*) FROM reports WHERE status IN ('OPEN', 'INVESTIGATING')) AS reports_pending,
                        (SELECT COUNT(*) FROM offerings WHERE status = 'IN_REVIEW') AS offerings_pending
                    """, rs -> {
                Map<String, Long> out = new LinkedHashMap<>();
                if (rs.next()) {
                    out.put("tutors", rs.getLong("tutors_pending"));
                    out.put("jobs", rs.getLong("jobs_pending"));
                    out.put("reports", rs.getLong("reports_pending"));
                    out.put("payouts", 0L);
                    out.put("offerings", rs.getLong("offerings_pending"));
                }
                return out;
            });
            model.addAttribute("adminSidebarCounts", counts == null ? Map.of() : counts);
        } catch (DataAccessException ex) {
            log.warn("Không đọc được bộ đếm thanh điều hướng quản trị: {}", ex.getMessage());
            model.addAttribute("adminSidebarCounts", Map.of());
        }
    }
}
