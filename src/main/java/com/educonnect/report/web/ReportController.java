package com.educonnect.report.web;

import com.educonnect.common.exception.ServiceProblem;
import com.educonnect.report.dto.ReportCreateForm;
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
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.List;
import java.util.Optional;

/** DAI-05 (A09): cổng gửi báo cáo vi phạm và theo dõi kết quả xử lý dành cho học viên và gia sư. */
@Controller
@Profile("db-dev")
public class ReportController {
    private final ReportService service;

    public ReportController(ReportService service) {
        this.service = service;
    }

    @GetMapping("/reports")
    public String list(@AuthenticationPrincipal AccountPrincipal principal,
                       @RequestParam(required = false) Long targetUserId,
                       @RequestParam(required = false) Long contractId,
                       @RequestParam(required = false) String returnTo,
                       @RequestParam(defaultValue = "0") int page,
                       Model model, HttpServletResponse response) {
        try {
            model.addAttribute("myReports", service.myReports(principal, page));
            if (targetUserId != null) {
                model.addAttribute("targetPreview", service.targetPreview(principal, targetUserId));
            }
        } catch (ServiceProblem problem) {
            if (problem.getStatus().value() == 403) throw problem;
            response.setStatus(problem.getStatus().value());
            model.addAttribute("pageError", problem.getMessage());
        }
        if (!model.containsAttribute("reportForm")) {
            ReportCreateForm form = new ReportCreateForm();
            form.setTargetUserId(targetUserId);
            form.setRelatedContractId(contractId);
            form.setReturnTo(safeReturnTo(returnTo));
            model.addAttribute("reportForm", form);
        }
        return "pages/report/index";
    }

    @GetMapping("/reports/detail")
    public String detail(@AuthenticationPrincipal AccountPrincipal principal,
                         @RequestParam(required = false) Long id,
                         Model model, HttpServletResponse response) {
        try {
            model.addAttribute("detail", service.myReportDetail(principal, id));
        } catch (ServiceProblem problem) {
            if (problem.getStatus().value() == 403) throw problem;
            response.setStatus(problem.getStatus().value());
            model.addAttribute("pageError", problem.getMessage());
        }
        return "pages/report/detail";
    }

    @PostMapping("/reports/submit")
    public String submit(@AuthenticationPrincipal AccountPrincipal principal,
                         @ModelAttribute("reportForm") ReportCreateForm form,
                         @RequestParam(value = "files", required = false) List<MultipartFile> files,
                         RedirectAttributes redirect) {
        String safeBack = safeReturnTo(form == null ? null : form.getReturnTo());
        try {
            ReportService.CreatedReport created = service.submit(principal, form, files);
            redirect.addFlashAttribute("reportSuccess",
                    "Đã gửi báo cáo " + created.publicCode() + " thành công. Bạn có thể theo dõi trạng thái xử lý bất kỳ lúc nào.");
            redirect.addFlashAttribute("success",
                    "Đã gửi báo cáo " + created.publicCode() + " thành công. Quản trị viên sẽ tiếp nhận và kiểm tra.");
            if (safeBack != null && !"/reports".equals(safeBack)) {
                return "redirect:" + safeBack;
            }
            return "redirect:/reports/detail?id=" + created.id();
        } catch (ServiceProblem problem) {
            if (safeBack != null && !"/reports".equals(safeBack)) {
                redirect.addFlashAttribute("reportError", problem.getMessage());
                redirect.addFlashAttribute("reportForm", form);
                return "redirect:" + safeBack;
            }
            redirect.addFlashAttribute("pageError", problem.getMessage());
            redirect.addFlashAttribute("reportForm", form);
            String backUrl = UriComponentsBuilder.fromPath("/reports")
                    .queryParamIfPresent("targetUserId", Optional.ofNullable(form == null ? null : form.getTargetUserId()))
                    .queryParamIfPresent("contractId", Optional.ofNullable(form == null ? null : form.getRelatedContractId()))
                    .build().encode().toUriString();
            return "redirect:" + backUrl;
        }
    }

    /** Chống open-redirect: chỉ cho phép đường dẫn nội bộ hợp lệ. */
    public static String safeReturnTo(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String candidate = raw.strip();
        if (!candidate.startsWith("/") || candidate.startsWith("//") || candidate.contains("://")
                || candidate.contains("\r") || candidate.contains("\n")) {
            return null;
        }
        if (candidate.startsWith("/contract/student-detail")
                || candidate.startsWith("/contract/tutor-detail")
                || candidate.startsWith("/tutor/profile")
                || candidate.startsWith("/reports")) {
            return candidate;
        }
        return null;
    }
}
