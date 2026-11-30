package com.educonnect.admin.web;

import com.educonnect.admin.dto.TutorRevenueDashboardDTO;
import com.educonnect.admin.service.StatisticsService;
import com.educonnect.security.AccountPrincipal;
import com.educonnect.tutor.web.TutorManagePageController;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestParam;

/** DAI-06 (A11, BB10, BB11): cung cấp dữ liệu tab "Doanh thu" cho trang Quản lý giảng dạy (/tutor/manage). */
@ControllerAdvice(assignableTypes = TutorManagePageController.class)
public class TutorRevenueAdvice {
    private final ObjectProvider<StatisticsService> statistics;

    public TutorRevenueAdvice(ObjectProvider<StatisticsService> statistics) {
        this.statistics = statistics;
    }

    @ModelAttribute("tutorRevenue")
    public TutorRevenueDashboardDTO tutorRevenue(
            @AuthenticationPrincipal AccountPrincipal user,
            @RequestParam(required = false) String revFrom,
            @RequestParam(required = false) String revTo,
            @RequestParam(required = false) String revMetric) {
        StatisticsService service = statistics.getIfAvailable();
        if (service == null || user == null) {
            return TutorRevenueDashboardDTO.empty();
        }
        try {
            return service.tutorRevenue(user, revFrom, revTo, revMetric);
        } catch (RuntimeException ignored) {
            return TutorRevenueDashboardDTO.empty();
        }
    }
}
