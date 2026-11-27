package com.educonnect.moderation.web;

import com.educonnect.admin.dto.AdminManageDTO;
import com.educonnect.admin.dto.OfferingReviewDTO;
import com.educonnect.admin.dto.TutorReviewQueueDTO;
import com.educonnect.job.domain.JobPostStatus;
import com.educonnect.job.dto.JobResponse;
import com.educonnect.moderation.domain.ModerationTargetType;
import com.educonnect.moderation.service.ModerationService;
import com.educonnect.security.AccountPrincipal;
import com.educonnect.tutor.domain.TutorReviewStatus;
import com.educonnect.tutor.dto.TutorProfileDTO;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.Page;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.ModelAndView;

import java.util.List;
import java.util.Map;

/**
 * BS01: Bổ sung dữ liệu sàng lọc AI (aiBadges, aiSummary, aiDetail, currentAdminUrl) vào Model
 * của cả 3 hàng đợi và 3 trang chi tiết duyệt mà không làm rò rỉ phụ thuộc sang module của thành viên khác.
 */
public class ModerationViewInterceptor implements HandlerInterceptor {
    private final ModerationService moderationService;

    public ModerationViewInterceptor(ModerationService moderationService) {
        this.moderationService = moderationService;
    }

    @Override
    @SuppressWarnings("unchecked")
    public void postHandle(HttpServletRequest request,
                           HttpServletResponse response,
                           Object handler,
                           ModelAndView modelAndView) {
        if (modelAndView == null || modelAndView.getViewName() == null) return;
        String view = modelAndView.getViewName();
        if (view.startsWith("redirect:") || view.startsWith("forward:")) return;

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof AccountPrincipal principal)) return;
        boolean isAdmin = principal.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
        if (!isAdmin) return;

        Map<String, Object> model = modelAndView.getModel();
        String path = request.getRequestURI().substring(request.getContextPath().length());
        String query = request.getQueryString();
        model.put("currentAdminUrl", query == null || query.isBlank() ? path : path + "?" + query);

        switch (path) {
            case "/admin/job-review-queue" -> {
                Object jobsObj = model.get("jobs");
                if (jobsObj instanceof Page<?> jobsPage) {
                    List<Long> ids = jobsPage.getContent().stream()
                            .filter(JobResponse.class::isInstance)
                            .map(item -> ((JobResponse) item).id())
                            .toList();
                    boolean pending = model.get("selectedStatus") == JobPostStatus.PENDING;
                    var data = moderationService.loadQueueBadges(principal, ModerationTargetType.JOB_POST, ids, pending);
                    model.put("aiBadges", data.badges());
                    model.put("aiSummary", data.summary());
                }
            }
            case "/admin/job-review-detail" -> {
                if (model.get("job") instanceof JobResponse job) {
                    model.put("aiDetail", moderationService.loadDetailBadge(principal, ModerationTargetType.JOB_POST, job.id()));
                }
            }
            case "/admin/tutor-review-queue" -> {
                if (model.get("queue") instanceof TutorReviewQueueDTO queue) {
                    List<Long> ids = queue.rows().stream().map(TutorReviewQueueDTO.Row::userId).toList();
                    boolean pending = model.get("status") == TutorReviewStatus.PENDING;
                    var data = moderationService.loadQueueBadges(principal, ModerationTargetType.TUTOR_PROFILE, ids, pending);
                    model.put("aiBadges", data.badges());
                    model.put("aiSummary", data.summary());
                }
            }
            case "/admin/tutor-review-detail" -> {
                if (model.get("profile") instanceof TutorProfileDTO profile) {
                    model.put("aiDetail", moderationService.loadDetailBadge(principal, ModerationTargetType.TUTOR_PROFILE, profile.userId()));
                }
            }
            case "/admin/manage" -> {
                if ("offerings".equals(model.get("tab"))
                        && model.get("offerings") instanceof AdminManageDTO.PageResult<?> pageResult) {
                    List<Long> ids = pageResult.rows().stream()
                            .filter(AdminManageDTO.OfferingRow.class::isInstance)
                            .map(r -> ((AdminManageDTO.OfferingRow) r).id())
                            .toList();
                    Object statusFilter = model.get("status");
                    boolean pendingView = statusFilter == null || "".equals(statusFilter) || "IN_REVIEW".equals(statusFilter);
                    var data = moderationService.loadQueueBadges(principal, ModerationTargetType.OFFERING, ids, pendingView);
                    model.put("aiBadges", data.badges());
                    model.put("aiSummary", data.summary());
                }
            }
            case "/admin/offering-review-detail" -> {
                if (model.get("offering") instanceof OfferingReviewDTO offering) {
                    model.put("aiDetail", moderationService.loadDetailBadge(principal, ModerationTargetType.OFFERING, offering.id()));
                }
            }
            default -> {}
        }
    }
}
