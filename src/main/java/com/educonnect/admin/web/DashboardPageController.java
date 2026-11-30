package com.educonnect.admin.web;

import com.educonnect.admin.dto.AdminDashboardDTO;
import com.educonnect.admin.service.StatisticsService;
import com.educonnect.security.AccountPrincipal;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** DAI-06 (BB10, BB11): trang Tổng quan quản trị (/admin/dashboard) kết nối dữ liệu thực từ MySQL. */
@Controller
@Profile("db-dev")
public class DashboardPageController {
    private static final String VIEW = "pages/admin/dashboard";

    private final StatisticsService statisticsService;

    public DashboardPageController(StatisticsService statisticsService) {
        this.statisticsService = statisticsService;
    }

    @GetMapping("/admin/dashboard")
    public String dashboard(@AuthenticationPrincipal AccountPrincipal principal,
                            @RequestParam(required = false) String from,
                            @RequestParam(required = false) String to,
                            @RequestParam(required = false) String metric,
                            Model model,
                            HttpServletResponse response) {
        AdminDashboardDTO dashboard = statisticsService.adminDashboard(principal, from, to, metric);
        model.addAttribute("dashboard", dashboard);
        if (dashboard.revenueSeries().invalid()) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            model.addAttribute("errorMessage", "Khoảng ngày không hợp lệ: ngày bắt đầu phải trước hoặc bằng ngày kết thúc.");
        }
        return VIEW;
    }
}
