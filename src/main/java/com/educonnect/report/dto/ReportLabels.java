package com.educonnect.report.dto;

import com.educonnect.admin.domain.ReportReason;
import com.educonnect.admin.domain.ReportStatus;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.Locale;

/** DAI-05: nhãn hiển thị tiếng Việt thống nhất cho lý do, trạng thái báo cáo và tiền tệ. */
public final class ReportLabels {
    private static final Locale VI = Locale.forLanguageTag("vi-VN");

    private ReportLabels() {}

    public static String reasonLabel(ReportReason reason) {
        if (reason == null) return "Khác";
        return switch (reason) {
            case CONTENT -> "Nội dung khóa học / hồ sơ";
            case CONDUCT -> "Thái độ & ứng xử";
            case PAYMENT -> "Thanh toán & học phí";
            case NO_SHOW -> "Vắng buổi học không báo";
            case OTHER -> "Vấn đề khác";
        };
    }

    public static String statusLabel(ReportStatus status) {
        if (status == null) return "Không xác định";
        return switch (status) {
            case OPEN -> "Mới tiếp nhận";
            case INVESTIGATING -> "Đang xác minh";
            case RESOLVED -> "Đã xử lý";
            case DISMISSED -> "Đã bác bỏ";
        };
    }

    public static String statusBadge(ReportStatus status) {
        if (status == null) return "badge--neutral";
        return switch (status) {
            case OPEN -> "badge--info";
            case INVESTIGATING -> "badge--warning";
            case RESOLVED -> "badge--success";
            case DISMISSED -> "badge--neutral";
        };
    }

    public static String initials(String name) {
        String[] parts = name == null ? new String[0] : name.strip().split("\\s+");
        if (parts.length == 0 || parts[0].isEmpty()) return "?";
        String first = parts[0].substring(0, 1);
        return (parts.length == 1 ? first : first + parts[parts.length - 1].substring(0, 1)).toUpperCase(Locale.ROOT);
    }

    public static String preview(String text, int maxLength) {
        if (text == null) return "";
        String normalized = text.strip().replaceAll("\\s+", " ");
        if (normalized.length() <= maxLength) return normalized;
        return normalized.substring(0, Math.max(0, maxLength - 1)) + "…";
    }

    public static String vnd(BigDecimal amount) {
        if (amount == null) return "0 đ";
        NumberFormat format = NumberFormat.getNumberInstance(VI);
        format.setMaximumFractionDigits(0);
        return format.format(amount) + " đ";
    }
}
