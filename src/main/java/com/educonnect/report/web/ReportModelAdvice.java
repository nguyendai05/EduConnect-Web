package com.educonnect.report.web;

import com.educonnect.contract.web.ContractPageController;
import com.educonnect.report.dto.ContractReportPanelDTO;
import com.educonnect.report.dto.ReportCreateForm;
import com.educonnect.report.service.ReportService;
import com.educonnect.security.AccountPrincipal;
import com.educonnect.tutor.web.TutorDiscoveryPageController;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * DAI-05 (A09): tự động cấp thông tin gửi/xem báo cáo vi phạm cho chi tiết hợp đồng và hồ sơ gia sư
 * mà không phải sửa controller của Huy hoặc Đạt.
 */
@ControllerAdvice(assignableTypes = {
        ContractPageController.class,
        TutorDiscoveryPageController.class
})
@Profile("db-dev")
public class ReportModelAdvice {
    private final ObjectProvider<ReportService> services;

    public ReportModelAdvice(ObjectProvider<ReportService> services) {
        this.services = services;
    }

    @ModelAttribute
    void populateReportContext(Model model,
                               @AuthenticationPrincipal AccountPrincipal principal,
                               HttpServletRequest request) {
        ReportService service = services.getIfAvailable();
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if ("/contract/student-detail".equals(path) || "/contract/tutor-detail".equals(path)) {
            Long contractId = parseLong(request.getParameter("contract"));
            ContractReportPanelDTO panel = (service == null || contractId == null)
                    ? ContractReportPanelDTO.empty()
                    : safeContractPanel(service, principal, contractId);
            model.addAttribute("contractReport", panel);
            if (!model.containsAttribute("reportForm")) {
                ReportCreateForm form = new ReportCreateForm();
                form.setRelatedContractId(contractId);
                form.setTargetUserId(panel.counterpartyId());
                form.setReturnTo(path + (contractId != null ? "?contract=" + contractId + "#report-section" : ""));
                model.addAttribute("reportForm", form);
            }
            return;
        }
        if ("/tutor/profile".equals(path)) {
            Long tutorId = parseLong(request.getParameter("id"));
            boolean canReportTutor = principal != null && tutorId != null
                    && !tutorId.equals(principal.getId())
                    && principal.getAuthorities().stream()
                    .anyMatch(a -> "ROLE_LEARNER".equals(a.getAuthority()) || "ROLE_TUTOR".equals(a.getAuthority()));
            model.addAttribute("canReportTutor", canReportTutor);
        }
    }

    private ContractReportPanelDTO safeContractPanel(ReportService service, AccountPrincipal principal, Long contractId) {
        try {
            ContractReportPanelDTO panel = service.contractPanel(principal, contractId);
            return panel != null ? panel : ContractReportPanelDTO.empty();
        } catch (RuntimeException ignored) {
            return ContractReportPanelDTO.empty();
        }
    }

    private static Long parseLong(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            long parsed = Long.parseLong(value.strip());
            return parsed > 0 ? parsed : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
