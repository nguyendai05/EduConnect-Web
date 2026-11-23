package com.educonnect.review.web;

import com.educonnect.common.exception.ServiceProblem;
import com.educonnect.lesson.domain.ReviewStatus;
import com.educonnect.review.dto.ReviewForm;
import com.educonnect.review.service.ReviewService;
import com.educonnect.security.AccountPrincipal;
import jakarta.validation.Valid;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** DAI-04 (TC04): nhận biểu mẫu gửi đánh giá của học viên và kiểm duyệt đánh giá của quản trị viên. */
@Controller
@Profile("db-dev")
public class ReviewController {
    private final ReviewService service;

    public ReviewController(ReviewService service) {
        this.service = service;
    }

    @PostMapping("/reviews/submit")
    public String submit(@Valid @ModelAttribute("reviewForm") ReviewForm form,
                         BindingResult errors,
                         @AuthenticationPrincipal AccountPrincipal principal,
                         RedirectAttributes redirect) {
        String target = form != null && form.getContractId() != null && form.getContractId() > 0
                ? "redirect:/contract/student-detail?contract=" + form.getContractId() + "#review-section"
                : "redirect:/order/history";
        if (errors.hasErrors()) {
            String firstError = errors.getAllErrors().isEmpty()
                    ? "Vui lòng kiểm tra lại số sao và nội dung nhận xét."
                    : errors.getAllErrors().get(0).getDefaultMessage();
            redirect.addFlashAttribute("error", firstError);
            redirect.addFlashAttribute("reviewForm", form);
            return target;
        }
        try {
            service.submit(principal, form);
            redirect.addFlashAttribute("message", "Cảm ơn bạn đã gửi đánh giá! Đánh giá đã được hiển thị công khai trên hồ sơ gia sư.");
        } catch (ServiceProblem problem) {
            redirect.addFlashAttribute("error", problem.getMessage());
            redirect.addFlashAttribute("reviewForm", form);
        }
        return target;
    }

    @PostMapping("/reviews/update")
    public String update(@Valid @ModelAttribute("reviewForm") ReviewForm form,
                         BindingResult errors,
                         @AuthenticationPrincipal AccountPrincipal principal,
                         RedirectAttributes redirect) {
        String target = form != null && form.getContractId() != null && form.getContractId() > 0
                ? "redirect:/contract/student-detail?contract=" + form.getContractId() + "#review-section"
                : "redirect:/order/history";
        if (errors.hasErrors()) {
            String firstError = errors.getAllErrors().isEmpty()
                    ? "Vui lòng kiểm tra lại số sao và nội dung nhận xét."
                    : errors.getAllErrors().get(0).getDefaultMessage();
            redirect.addFlashAttribute("error", firstError);
            redirect.addFlashAttribute("reviewForm", form);
            return target;
        }
        try {
            service.update(principal, form);
            redirect.addFlashAttribute("message", "Đã cập nhật đánh giá của bạn.");
        } catch (ServiceProblem problem) {
            redirect.addFlashAttribute("error", problem.getMessage());
            redirect.addFlashAttribute("reviewForm", form);
        }
        return target;
    }

    @PostMapping("/admin/reviews/{id}/moderate")
    public String moderate(@PathVariable("id") Long reviewId,
                           @RequestParam("action") String action,
                           @RequestParam(value = "reason", defaultValue = "") String reason,
                           @RequestParam(value = "returnTo", required = false) String returnTo,
                           @AuthenticationPrincipal AccountPrincipal admin,
                           RedirectAttributes redirect) {
        String destination = safeReturnTo(returnTo);
        ReviewStatus targetStatus = "restore".equalsIgnoreCase(action) ? ReviewStatus.PUBLISHED : ReviewStatus.HIDDEN;
        try {
            service.moderate(admin, reviewId, targetStatus, reason);
            redirect.addFlashAttribute("message", targetStatus == ReviewStatus.HIDDEN
                    ? "Đã tạm ẩn đánh giá và ghi nhận vào nhật ký hệ thống."
                    : "Đã khôi phục hiển thị đánh giá.");
        } catch (ServiceProblem problem) {
            redirect.addFlashAttribute("error", problem.getMessage());
        }
        return "redirect:" + destination;
    }

    /** Chặn chuyển hướng mở: chỉ cho phép đường dẫn nội bộ hợp lệ của hồ sơ gia sư, chi tiết khóa học hoặc nhật ký. */
    public static String safeReturnTo(String raw) {
        if (raw == null || raw.isBlank()) return "/admin/audit-logs";
        String candidate = raw.strip();
        if (candidate.startsWith("//") || candidate.contains("://") || candidate.contains("\r") || candidate.contains("\n")) {
            return "/admin/audit-logs";
        }
        if (candidate.startsWith("/tutor/profile") || candidate.startsWith("/catalog/detail") || candidate.startsWith("/admin/audit-logs")) {
            return candidate;
        }
        return "/admin/audit-logs";
    }
}
