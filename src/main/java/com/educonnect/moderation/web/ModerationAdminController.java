package com.educonnect.moderation.web;

import com.educonnect.common.exception.ServiceProblem;
import com.educonnect.moderation.domain.ModerationTargetType;
import com.educonnect.moderation.dto.BulkApproveResultDTO;
import com.educonnect.moderation.dto.ModerationBadgeDTO;
import com.educonnect.moderation.service.ModerationService;
import com.educonnect.security.AccountPrincipal;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.List;

/**
 * BS01: Các thao tác quản trị viên kích hoạt phân tích AI và duyệt nhanh hàng loạt
 * có kiểm tra phiên bản (chỉ ADMIN).
 */
@Controller
@Profile("db-dev")
@RequestMapping("/admin/moderation")
public class ModerationAdminController {
    private final ModerationService moderationService;

    public ModerationAdminController(ModerationService moderationService) {
        this.moderationService = moderationService;
    }

    @PostMapping("/scan")
    public String scanPending(@AuthenticationPrincipal AccountPrincipal principal,
                              @RequestParam("targetType") ModerationTargetType targetType,
                              @RequestParam(value = "returnTo", required = false) String returnTo,
                              RedirectAttributes redirect) {
        String destination = safeAdminReturn(returnTo, targetType.queuePath());
        try {
            ModerationService.ScanReport report = moderationService.scanPendingQueue(principal, targetType);
            if (report.totalCandidates() == 0) {
                redirect.addFlashAttribute("success", "Tất cả mục chờ duyệt hiện đã có kết quả phân tích AI mới nhất.");
            } else if (report.succeeded() > 0 && report.failed() == 0) {
                redirect.addFlashAttribute("success",
                        "Đã phân tích AI thành công " + report.succeeded() + " " + targetType.label().toLowerCase() + " chờ duyệt.");
            } else if (report.succeeded() > 0) {
                redirect.addFlashAttribute("success",
                        "Đã phân tích AI " + report.succeeded() + "/" + report.totalCandidates()
                                + " mục (" + report.failed() + " mục tạm thời chưa kết nối được AI).");
            } else {
                redirect.addFlashAttribute("pageError",
                        "Dịch vụ AI tạm thời không phản hồi. Các mục được giữ nguyên ở trạng thái 'Chưa phân tích' để duyệt thủ công an toàn.");
            }
        } catch (ServiceProblem problem) {
            if (problem.getStatus().value() == 403) throw problem;
            redirect.addFlashAttribute("pageError", problem.getMessage());
        }
        return "redirect:" + destination;
    }

    @PostMapping("/recheck")
    public String recheckSingle(@AuthenticationPrincipal AccountPrincipal principal,
                                @RequestParam("targetType") ModerationTargetType targetType,
                                @RequestParam("targetId") Long targetId,
                                @RequestParam(value = "returnTo", required = false) String returnTo,
                                RedirectAttributes redirect) {
        String destination = safeAdminReturn(returnTo, targetType.detailPath(targetId));
        try {
            ModerationBadgeDTO badge = moderationService.recheckOne(principal, targetType, targetId);
            if (badge.versionFresh()) {
                redirect.addFlashAttribute("success",
                        "Đã cập nhật phân tích AI: " + badge.badgeText() + " (" + badge.topConfidenceText() + ").");
            } else {
                redirect.addFlashAttribute("pageError",
                        "Không kết nối được dịch vụ AI lúc này. Bạn vẫn có thể xem xét và duyệt thủ công bình thường.");
            }
        } catch (ServiceProblem problem) {
            if (problem.getStatus().value() == 403 || problem.getStatus().value() == 404) throw problem;
            redirect.addFlashAttribute("pageError", problem.getMessage());
        }
        return "redirect:" + destination;
    }

    @PostMapping("/bulk-approve")
    public String bulkApprove(@AuthenticationPrincipal AccountPrincipal principal,
                              @RequestParam("targetType") ModerationTargetType targetType,
                              @RequestParam(value = "items", required = false) List<String> items,
                              @RequestParam(value = "returnTo", required = false) String returnTo,
                              RedirectAttributes redirect) {
        String destination = safeAdminReturn(returnTo, targetType.queuePath());
        try {
            BulkApproveResultDTO result = moderationService.bulkApprove(principal, targetType, items);
            if (result.approvedCount() > 0) {
                redirect.addFlashAttribute("success", result.summaryMessage(targetType.label()));
            } else {
                redirect.addFlashAttribute("pageError",
                        "Chưa duyệt được mục nào: " + (result.skippedReasons().isEmpty()
                                ? "các mục đã chọn không còn đủ điều kiện."
                                : result.skippedReasons().get(0)));
            }
        } catch (ServiceProblem problem) {
            if (problem.getStatus().value() == 403) throw problem;
            redirect.addFlashAttribute("pageError", problem.getMessage());
        }
        return "redirect:" + destination;
    }

    static String safeAdminReturn(String raw, String fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        String candidate = raw.strip();
        if (!candidate.startsWith("/admin/") || candidate.startsWith("//") || candidate.contains("://")
                || candidate.contains("\r") || candidate.contains("\n")) {
            return fallback;
        }
        return candidate;
    }
}
