package com.educonnect.review.web;

import com.educonnect.contract.web.ContractPageController;
import com.educonnect.lesson.web.CatalogPageController;
import com.educonnect.review.dto.ContractReviewStateDTO;
import com.educonnect.review.dto.ReviewForm;
import com.educonnect.review.dto.ReviewSectionDTO;
import com.educonnect.review.service.ReviewService;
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
 * DAI-04 (TC04, hợp đồng A08): tự động cung cấp dữ liệu đánh giá cho chi tiết hợp đồng, hồ sơ gia sư
 * và chi tiết khóa học mà không phải sửa controller của Huy hoặc Đạt.
 */
@ControllerAdvice(assignableTypes = {
        ContractPageController.class,
        TutorDiscoveryPageController.class,
        CatalogPageController.class
})
@Profile("db-dev")
public class ReviewModelAdvice {
    private final ObjectProvider<ReviewService> services;

    public ReviewModelAdvice(ObjectProvider<ReviewService> services) {
        this.services = services;
    }

    @ModelAttribute
    void populateReviews(Model model, @AuthenticationPrincipal AccountPrincipal principal, HttpServletRequest request) {
        ReviewService service = services.getIfAvailable();
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if ("/contract/student-detail".equals(path) || "/contract/tutor-detail".equals(path)) {
            Long contractId = parseLong(request.getParameter("contract"));
            ContractReviewStateDTO state = (service == null || contractId == null)
                    ? ContractReviewStateDTO.empty()
                    : safeContractState(service, principal, contractId);
            model.addAttribute("contractReview", state);
            if (!model.containsAttribute("reviewForm")) {
                ReviewForm form = new ReviewForm();
                form.setContractId(contractId);
                form.setRating(5);
                model.addAttribute("reviewForm", form);
            }
            return;
        }
        if ("/tutor/profile".equals(path)) {
            Long tutorId = parseLong(request.getParameter("id"));
            int reviewPage = parsePage(request.getParameter("reviewPage"));
            model.addAttribute("tutorReviews", (service == null || tutorId == null)
                    ? ReviewSectionDTO.empty()
                    : safeTutorReviews(service, tutorId, reviewPage));
            return;
        }
        if ("/catalog/detail".equals(path)) {
            Long offeringId = parseLong(request.getParameter("id"));
            int reviewPage = parsePage(request.getParameter("reviewPage"));
            model.addAttribute("offeringReviews", (service == null || offeringId == null)
                    ? ReviewSectionDTO.empty()
                    : safeOfferingReviews(service, offeringId, reviewPage));
        }
    }

    private ContractReviewStateDTO safeContractState(ReviewService service, AccountPrincipal principal, Long contractId) {
        try {
            return service.contractState(principal, contractId);
        } catch (RuntimeException ignored) {
            return ContractReviewStateDTO.empty();
        }
    }

    private ReviewSectionDTO safeTutorReviews(ReviewService service, Long tutorId, int page) {
        try {
            return service.forTutor(tutorId, page);
        } catch (RuntimeException ignored) {
            return ReviewSectionDTO.empty();
        }
    }

    private ReviewSectionDTO safeOfferingReviews(ReviewService service, Long offeringId, int page) {
        try {
            return service.forOffering(offeringId, page);
        } catch (RuntimeException ignored) {
            return ReviewSectionDTO.empty();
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

    private static int parsePage(String value) {
        if (value == null || value.isBlank()) return 0;
        try {
            return Math.max(0, Integer.parseInt(value.strip()));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}
