package com.educonnect.notification.web;

import com.educonnect.common.exception.ServiceProblem;
import com.educonnect.notification.service.NotificationService;
import com.educonnect.security.AccountPrincipal;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.Map;

/** Trang và API thông báo hệ thống của người dùng đã đăng nhập. */
@Controller
@Profile("db-dev")
public class NotificationController {
    private final NotificationService service;

    public NotificationController(NotificationService service) {
        this.service = service;
    }

    @GetMapping("/notifications")
    public String index(@AuthenticationPrincipal AccountPrincipal principal,
                        @RequestParam(defaultValue = "all") String filter,
                        @RequestParam(defaultValue = "0") int page,
                        Model model) {
        var dto = service.load(principal, filter, page);
        boolean isTutor = principal != null && principal.getAuthorities().stream()
                .anyMatch(a -> "ROLE_TUTOR".equals(a.getAuthority()));
        boolean isAdmin = principal != null && principal.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
        model.addAttribute("notifications", dto);
        model.addAttribute("isTutorAccount", isTutor);
        model.addAttribute("isAdminAccount", isAdmin);
        return "pages/notification/index";
    }

    @GetMapping("/notifications/unread-count")
    @ResponseBody
    public ResponseEntity<Map<String, Long>> unreadCount(@AuthenticationPrincipal AccountPrincipal principal) {
        return ResponseEntity.ok(Map.of("unread", service.unreadCount(principal)));
    }

    @PostMapping("/notifications/{id}/read")
    public String markRead(@PathVariable("id") Long id,
                           @RequestParam(required = false) String next,
                           @RequestParam(defaultValue = "all") String filter,
                           @RequestParam(defaultValue = "0") int page,
                           @AuthenticationPrincipal AccountPrincipal principal,
                           RedirectAttributes redirect) {
        try {
            service.markRead(principal, id);
            String target = safeInternalPath(next);
            if (target != null) {
                return "redirect:" + target;
            }
        } catch (ServiceProblem problem) {
            redirect.addFlashAttribute("pageError", problem.getMessage());
        }
        return "redirect:/notifications?filter=" + ("unread".equalsIgnoreCase(filter) ? "unread" : "all")
                + "&page=" + Math.max(0, page);
    }

    @PostMapping("/notifications/read-all")
    public String markAllRead(@RequestParam(defaultValue = "all") String filter,
                              @AuthenticationPrincipal AccountPrincipal principal,
                              RedirectAttributes redirect) {
        int count = service.markAllRead(principal);
        if (count > 0) {
            redirect.addFlashAttribute("success", "Đã đánh dấu đọc " + count + " thông báo.");
        }
        return "redirect:/notifications?filter=" + ("unread".equalsIgnoreCase(filter) ? "unread" : "all");
    }

    static String safeInternalPath(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String candidate = raw.strip();
        if (!candidate.startsWith("/") || candidate.startsWith("//") || candidate.contains("://")
                || candidate.contains("\r") || candidate.contains("\n")) {
            return null;
        }
        return candidate;
    }
}
