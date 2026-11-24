package com.educonnect.admin.web;

import com.educonnect.admin.domain.ReportStatus;
import com.educonnect.common.exception.ServiceProblem;
import com.educonnect.report.dto.ReportDecisionForm;
import com.educonnect.report.dto.ReportDetailDTO;
import com.educonnect.report.service.ReportService;
import com.educonnect.security.AccountPrincipal;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** DAI-05 (TC05): hàng đợi và chi tiết xử lý báo cáo & tranh chấp dành cho quản trị viên. */
@Controller
@Profile("db-dev")
public class ReportPageController {
    private final ReportService service;

    public ReportPageController(ReportService service) {
        this.service = service;
    }

    @GetMapping("/admin/reports")
    public String reports(@AuthenticationPrincipal AccountPrincipal principal,
                          @RequestParam(defaultValue = "all") String status,
                          @RequestParam(required = false) String reason,
                          @RequestParam(required = false) String q,
                          @RequestParam(defaultValue = "0") int page,
                          Model model, HttpServletResponse response) {
        try {
            model.addAttribute("queue", service.adminQueue(principal, status, reason, q, page));
        } catch (ServiceProblem problem) {
            if (problem.getStatus().value() == 403) throw problem;
            response.setStatus(problem.getStatus().value());
            model.addAttribute("pageError", problem.getMessage());
        }
        model.addAttribute("status", status == null ? "all" : status.strip().toLowerCase());
        model.addAttribute("reason", reason == null ? "" : reason.strip().toUpperCase());
        model.addAttribute("q", q == null ? "" : q.strip());
        return "pages/admin/reports";
    }

    @GetMapping("/admin/report-detail")
    public String reportDetail(@AuthenticationPrincipal AccountPrincipal principal,
                               @RequestParam(required = false) String id,
                               Model model, HttpServletResponse response) {
        try {
            ReportDetailDTO detail = service.adminDetail(principal, id);
            model.addAttribute("detail", detail);
            if (!model.containsAttribute("form")) {
                ReportDecisionForm form = new ReportDecisionForm();
                form.setVersion(detail.version());
                model.addAttribute("form", form);
            }
        } catch (ServiceProblem problem) {
            if (problem.getStatus().value() == 403) throw problem;
            response.setStatus(problem.getStatus().value());
            model.addAttribute("pageError", problem.getMessage());
        }
        return "pages/admin/report-detail";
    }

    @PostMapping("/admin/report-detail")
    public String decide(@AuthenticationPrincipal AccountPrincipal principal,
                         @RequestParam Long id,
                         @ModelAttribute("form") ReportDecisionForm form,
                         Model model, HttpServletResponse response, RedirectAttributes redirect) {
        try {
            ReportStatus result = service.decide(principal, id, form);
            redirect.addFlashAttribute("success", switch (result) {
                case INVESTIGATING -> "Đã chuyển báo cáo sang trạng thái Đang xác minh và gán người thụ lý.";
                case RESOLVED -> "Đã xác nhận xử lý báo cáo, lưu vết kiểm toán và gửi thông báo.";
                case DISMISSED -> "Đã bác bỏ báo cáo, lưu vết kiểm toán và thông báo cho người gửi.";
                default -> "Đã cập nhật báo cáo.";
            });
            return "redirect:/admin/report-detail?id=" + id;
        } catch (ServiceProblem problem) {
            if (problem.getStatus().value() == 403) throw problem;
            response.setStatus(problem.getStatus().value());
            model.addAttribute("pageError", problem.getMessage());
            model.addAttribute("form", form);
            try {
                model.addAttribute("detail", service.adminDetail(principal, String.valueOf(id)));
            } catch (ServiceProblem reloadError) {
                if (reloadError.getStatus().value() == 403) throw reloadError;
            }
            return "pages/admin/report-detail";
        }
    }
}
