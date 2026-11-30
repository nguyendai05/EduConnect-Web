package com.educonnect.admin.service;

import com.educonnect.common.util.DateLabels;
import com.educonnect.user.domain.AccountStatus;
import jakarta.mail.MessagingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Gửi email tự động thông báo cho người dùng khi Quản trị viên khóa / vô hiệu hóa / mở khóa tài khoản,
 * kèm nguyên nhân và hướng dẫn liên hệ bộ phận hỗ trợ EduConnect khi có thắc mắc hoặc khiếu nại.
 */
@Service
@Profile("db-dev")
public class AccountStatusMailSender {
    private static final Logger log = LoggerFactory.getLogger(AccountStatusMailSender.class);
    private static final Pattern ANGLE_EMAIL = Pattern.compile("<([^<>\\s]+@[^<>\\s]+)>");

    public enum Outcome {
        SENT,
        SKIPPED_UNCONFIGURED,
        FAILED
    }

    private final JavaMailSender sender;
    private final String from;
    private final String supportEmail;
    private final String publicBaseUrl;

    public AccountStatusMailSender(
            JavaMailSender sender,
            @Value("${app.mail.from:}") String from,
            @Value("${app.mail.support-email:support@educonnect.vn}") String supportEmail,
            @Value("${app.password-reset.base-url:http://localhost:8080}") String publicBaseUrl) {
        this.sender = sender;
        this.from = from == null ? "" : from.strip();
        this.supportEmail = resolveSupportEmail(supportEmail, this.from);
        this.publicBaseUrl = normalizeBaseUrl(publicBaseUrl);
    }

    public Outcome sendStatusChangeNotice(
            Long userId,
            String publicCode,
            String displayName,
            String recipientEmail,
            AccountStatus targetStatus,
            String reason,
            Instant changedAt,
            Long version) {
        if (recipientEmail == null || recipientEmail.isBlank() || from.isBlank()) {
            log.warn("Bỏ qua gửi email trạng thái tài khoản userId={} vì thiếu cấu hình người gửi hoặc email nhận.", userId);
            return Outcome.SKIPPED_UNCONFIGURED;
        }

        String safeName = (displayName == null || displayName.isBlank()) ? "bạn" : displayName.strip();
        String safeCode = (publicCode == null || publicCode.isBlank()) ? ("#" + userId) : publicCode.strip();
        String safeReason = (reason == null || reason.isBlank()) ? "Theo quyết định kiểm duyệt của Quản trị viên." : reason.strip();
        String timeLabel = DateLabels.vietnam(changedAt == null ? Instant.now() : changedAt) + " (UTC+7)";

        String subject = switch (targetStatus) {
            case LOCKED -> "EduConnect - Thông báo tạm khóa tài khoản (" + safeCode + ")";
            case DISABLED -> "EduConnect - Thông báo vô hiệu hóa tài khoản (" + safeCode + ")";
            case ACTIVE -> "EduConnect - Tài khoản của bạn đã được mở khóa (" + safeCode + ")";
        };

        String plainText = buildPlainText(safeName, safeCode, recipientEmail.strip(), targetStatus, safeReason, timeLabel);
        String htmlBody = buildHtml(safeName, safeCode, recipientEmail.strip(), targetStatus, safeReason, timeLabel);

        try {
            var message = sender.createMimeMessage();
            var helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(from);
            helper.setTo(recipientEmail.strip());
            if (!supportEmail.isBlank() && supportEmail.contains("@")) {
                helper.setReplyTo(supportEmail);
            }
            helper.setSubject(subject);
            helper.setText(plainText, htmlBody);
            message.setHeader("Resend-Idempotency-Key",
                    "account-status/" + userId + "/" + (version == null ? 0L : version) + "/" + targetStatus.name());
            sender.send(message);
            return Outcome.SENT;
        } catch (MailException | MessagingException ex) {
            log.warn("Không gửi được email thông báo trạng thái {} tới {} (userId={}): {}",
                    targetStatus, recipientEmail, userId, ex.getMessage());
            return Outcome.FAILED;
        }
    }

    public String getSupportEmail() {
        return supportEmail;
    }

    private String buildPlainText(String name, String code, String email, AccountStatus status, String reason, String timeLabel) {
        return switch (status) {
            case LOCKED -> "Xin chào " + name + ",\n\n"
                    + "Hệ thống EduConnect thông báo tài khoản của bạn vừa bị TẠM KHÓA bởi Quản trị viên.\n\n"
                    + "• Mã tài khoản: " + code + "\n"
                    + "• Email đăng ký: " + email + "\n"
                    + "• Trạng thái mới: Tạm khóa\n"
                    + "• Thời gian áp dụng: " + timeLabel + "\n"
                    + "• Lý do: " + reason + "\n\n"
                    + "Các phiên đăng nhập hiện tại của tài khoản đã được thu hồi tự động. Trong thời gian tạm khóa, bạn tạm thời không thể đăng nhập hoặc thực hiện giao dịch mới trên nền tảng.\n\n"
                    + "HỖ TRỢ & GIẢI ĐÁP THẮC MẮC:\n"
                    + "Nếu bạn có thắc mắc về quyết định này hoặc cần gửi thông tin giải trình để được xem xét mở khóa, vui lòng liên hệ Bộ phận Hỗ trợ EduConnect:\n"
                    + "• Email hỗ trợ: " + supportEmail + " (hoặc phản hồi trực tiếp email này)\n"
                    + "• Nội dung cung cấp: Mã tài khoản (" + code + "), email đăng ký (" + email + ") và nội dung cần hỗ trợ.\n\n"
                    + "Trân trọng,\nĐội ngũ Quản trị & Hỗ trợ EduConnect";
            case DISABLED -> "Xin chào " + name + ",\n\n"
                    + "Hệ thống EduConnect thông báo tài khoản của bạn đã bị VÔ HIỆU HÓA bởi Quản trị viên.\n\n"
                    + "• Mã tài khoản: " + code + "\n"
                    + "• Email đăng ký: " + email + "\n"
                    + "• Trạng thái mới: Vô hiệu hóa\n"
                    + "• Thời gian áp dụng: " + timeLabel + "\n"
                    + "• Lý do: " + reason + "\n\n"
                    + "Toàn bộ phiên đăng nhập đang mở đã được thu hồi và quyền truy cập tài khoản trên hệ thống EduConnect đã bị ngừng.\n\n"
                    + "HỖ TRỢ & GIẢI ĐÁP THẮC MẮC:\n"
                    + "Nếu bạn cho rằng có sự nhầm lẫn hoặc cần hỗ trợ tra soát các hợp đồng / số dư liên quan, vui lòng liên hệ Bộ phận Hỗ trợ EduConnect:\n"
                    + "• Email hỗ trợ: " + supportEmail + " (hoặc phản hồi trực tiếp email này)\n"
                    + "• Nội dung cung cấp: Mã tài khoản (" + code + "), email đăng ký (" + email + ") và chi tiết thắc mắc.\n\n"
                    + "Trân trọng,\nĐội ngũ Quản trị & Hỗ trợ EduConnect";
            case ACTIVE -> "Xin chào " + name + ",\n\n"
                    + "Tài khoản EduConnect của bạn (" + code + ") đã được Quản trị viên MỞ KHÓA và khôi phục hoạt động bình thường.\n\n"
                    + "• Thời gian áp dụng: " + timeLabel + "\n"
                    + "• Ghi chú từ Quản trị viên: " + reason + "\n"
                    + "• Đăng nhập tại: " + publicBaseUrl + "/auth/login\n\n"
                    + "Nếu bạn có bất kỳ thắc mắc nào cần hỗ trợ thêm, vui lòng liên hệ Bộ phận Hỗ trợ EduConnect qua email " + supportEmail + ".\n\n"
                    + "Trân trọng,\nĐội ngũ Quản trị & Hỗ trợ EduConnect";
        };
    }

    private String buildHtml(String name, String code, String email, AccountStatus status, String reason, String timeLabel) {
        String escName = HtmlUtils.htmlEscape(name);
        String escCode = HtmlUtils.htmlEscape(code);
        String escEmail = HtmlUtils.htmlEscape(email);
        String escReason = HtmlUtils.htmlEscape(reason);
        String escTime = HtmlUtils.htmlEscape(timeLabel);
        String escSupport = HtmlUtils.htmlEscape(supportEmail);
        String escLoginUrl = HtmlUtils.htmlEscape(publicBaseUrl + "/auth/login");

        String badgeBg = switch (status) {
            case LOCKED -> "#FEF3C7";
            case DISABLED -> "#FEE2E2";
            case ACTIVE -> "#DCFCE7";
        };
        String badgeColor = switch (status) {
            case LOCKED -> "#92400E";
            case DISABLED -> "#991B1B";
            case ACTIVE -> "#166534";
        };
        String statusTitle = switch (status) {
            case LOCKED -> "Thông báo tạm khóa tài khoản";
            case DISABLED -> "Thông báo vô hiệu hóa tài khoản";
            case ACTIVE -> "Thông báo mở khóa tài khoản";
        };
        String statusBadge = switch (status) {
            case LOCKED -> "Tạm khóa";
            case DISABLED -> "Vô hiệu hóa";
            case ACTIVE -> "Đang hoạt động";
        };
        String introHtml = switch (status) {
            case LOCKED -> "Tài khoản EduConnect của bạn vừa được Quản trị viên chuyển sang trạng thái <strong>Tạm khóa</strong>. Các phiên đăng nhập hiện tại đã được thu hồi tự động và bạn tạm thời không thể đăng nhập sử dụng dịch vụ.";
            case DISABLED -> "Tài khoản EduConnect của bạn đã bị <strong>Vô hiệu hóa</strong> bởi Quản trị viên. Toàn bộ phiên đăng nhập đang mở đã được thu hồi và quyền truy cập tài khoản trên hệ thống đã bị ngừng.";
            case ACTIVE -> "Tài khoản EduConnect của bạn đã được Quản trị viên <strong>Mở khóa</strong> và khôi phục hoạt động bình thường. Hiện tại bạn đã có thể đăng nhập lại hệ thống.";
        };
        String reasonLabel = status == AccountStatus.ACTIVE ? "Ghi chú từ Quản trị viên" : "Lý do áp dụng";
        String actionOrSupportHtml = status == AccountStatus.ACTIVE
                ? "<p style=\"margin:16px 0;\"><a href=\"" + escLoginUrl + "\" style=\"display:inline-block;padding:10px 18px;background:#14532D;color:#FFFFFF;text-decoration:none;border-radius:6px;font-weight:600;\">Đăng nhập EduConnect</a></p>"
                  + "<p style=\"margin:12px 0 0;color:#4B5563;font-size:14px;\">Nếu cần hỗ trợ thêm, vui lòng liên hệ Bộ phận Hỗ trợ qua email <a href=\"mailto:" + escSupport + "\" style=\"color:#14532D;font-weight:600;\">" + escSupport + "</a>.</p>"
                : "<div style=\"margin-top:20px;padding:14px 16px;background:#F8FAFC;border-left:4px solid #14532D;border-radius:6px;\">"
                  + "<p style=\"margin:0 0 6px;font-weight:700;color:#111827;\">Cần giải đáp thắc mắc hoặc hỗ trợ mở khóa?</p>"
                  + "<p style=\"margin:0;color:#374151;font-size:14px;line-height:1.6;\">Nếu bạn cho rằng đây là sự nhầm lẫn hoặc cần gửi thông tin giải trình / khiếu nại, vui lòng liên hệ <strong>Bộ phận Hỗ trợ EduConnect</strong> qua email "
                  + "<a href=\"mailto:" + escSupport + "?subject=" + HtmlUtils.htmlEscape("Hỗ trợ tài khoản " + code) + "\" style=\"color:#14532D;font-weight:600;\">" + escSupport + "</a> "
                  + "(hoặc phản hồi trực tiếp email này) kèm theo <strong>Mã tài khoản (" + escCode + ")</strong> và <strong>Email đăng ký</strong> để được kiểm tra sớm nhất.</p>"
                  + "</div>";

        return "<!doctype html><html lang=\"vi\"><body style=\"margin:0;padding:24px;background:#F3F4F6;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Arial,sans-serif;color:#1F2937;\">"
                + "<div style=\"max-width:600px;margin:0 auto;background:#FFFFFF;border:1px solid #E5E7EB;border-radius:12px;overflow:hidden;\">"
                + "<div style=\"padding:18px 24px;background:#14532D;color:#FFFFFF;\">"
                + "<strong style=\"font-size:18px;letter-spacing:0.2px;\">EduConnect</strong>"
                + "<span style=\"float:right;padding:3px 10px;border-radius:999px;background:" + badgeBg + ";color:" + badgeColor + ";font-size:12px;font-weight:700;\">" + statusBadge + "</span>"
                + "</div>"
                + "<div style=\"padding:24px;\">"
                + "<h2 style=\"margin:0 0 12px;font-size:20px;color:#111827;\">" + statusTitle + "</h2>"
                + "<p style=\"margin:0 0 12px;line-height:1.6;\">Xin chào <strong>" + escName + "</strong>,</p>"
                + "<p style=\"margin:0 0 16px;line-height:1.6;\">" + introHtml + "</p>"
                + "<table role=\"presentation\" style=\"width:100%;border-collapse:collapse;background:#F9FAFB;border:1px solid #E5E7EB;border-radius:8px;\">"
                + "<tr><td style=\"padding:10px 14px;border-bottom:1px solid #E5E7EB;color:#6B7280;width:38%;font-size:14px;\">Mã tài khoản</td><td style=\"padding:10px 14px;border-bottom:1px solid #E5E7EB;font-weight:600;font-size:14px;\">" + escCode + "</td></tr>"
                + "<tr><td style=\"padding:10px 14px;border-bottom:1px solid #E5E7EB;color:#6B7280;font-size:14px;\">Email đăng ký</td><td style=\"padding:10px 14px;border-bottom:1px solid #E5E7EB;font-size:14px;\">" + escEmail + "</td></tr>"
                + "<tr><td style=\"padding:10px 14px;border-bottom:1px solid #E5E7EB;color:#6B7280;font-size:14px;\">Thời gian áp dụng</td><td style=\"padding:10px 14px;border-bottom:1px solid #E5E7EB;font-size:14px;\">" + escTime + "</td></tr>"
                + "<tr><td style=\"padding:10px 14px;color:#6B7280;font-size:14px;vertical-align:top;\">" + reasonLabel + "</td><td style=\"padding:10px 14px;font-weight:600;color:#111827;font-size:14px;line-height:1.5;\">" + escReason + "</td></tr>"
                + "</table>"
                + actionOrSupportHtml
                + "<p style=\"margin:22px 0 0;color:#6B7280;font-size:13px;line-height:1.5;\">Trân trọng,<br><strong>Đội ngũ Quản trị &amp; Hỗ trợ EduConnect</strong></p>"
                + "</div></div></body></html>";
    }

    private static String resolveSupportEmail(String configuredSupport, String fromHeader) {
        if (configuredSupport != null && !configuredSupport.isBlank()) {
            return configuredSupport.strip();
        }
        if (fromHeader != null && !fromHeader.isBlank()) {
            Matcher matcher = ANGLE_EMAIL.matcher(fromHeader);
            if (matcher.find()) {
                return matcher.group(1).strip();
            }
            if (fromHeader.contains("@") && !fromHeader.contains(" ")) {
                return fromHeader.strip();
            }
        }
        return "support@educonnect.vn";
    }

    private static String normalizeBaseUrl(String raw) {
        if (raw == null || raw.isBlank()) return "http://localhost:8080";
        String trimmed = raw.strip();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }
}
