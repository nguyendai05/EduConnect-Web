package com.educonnect.notification.dto;

import com.educonnect.common.util.DateLabels;

import java.time.Instant;
import java.util.List;

/** Dữ liệu trang trung tâm thông báo của người dùng đã đăng nhập. */
public record NotificationDTO(
        String filter,
        List<Row> rows,
        int page,
        int size,
        long total,
        long unreadCount) {

    public record Row(
            Long id,
            String notificationType,
            String title,
            String body,
            Long orderId,
            Long refundId,
            Long reportId,
            boolean unread,
            Instant createdAt,
            Instant readAt) {

        public String createdLabel() {
            return DateLabels.vietnam(createdAt);
        }

        public String typeLabel() {
            if (notificationType == null) return "Hệ thống";
            return switch (notificationType) {
                case "TUTOR_REVIEW" -> "Hồ sơ gia sư";
                case "OFFERING_REVIEW" -> "Khóa học";
                case "JOB_REVIEW" -> "Tin tìm gia sư";
                case "REVIEW_CREATED", "REVIEW_UPDATED", "REVIEW_MODERATED" -> "Đánh giá";
                case "REPORT_CREATED", "REPORT_INVESTIGATED", "REPORT_DECIDED" -> "Báo cáo & tranh chấp";
                case "ACCOUNT_STATUS" -> "Tài khoản";
                case "ORDER", "PAYMENT", "CONTRACT" -> "Đơn & hợp đồng";
                default -> "Hệ thống";
            };
        }

        public String badgeClass() {
            if (notificationType == null) return "badge--neutral";
            return switch (notificationType) {
                case "TUTOR_REVIEW", "OFFERING_REVIEW", "JOB_REVIEW" -> "badge--info";
                case "REVIEW_CREATED", "REVIEW_UPDATED" -> "badge--success";
                case "REPORT_CREATED", "REPORT_INVESTIGATED", "REPORT_DECIDED", "REVIEW_MODERATED", "ACCOUNT_STATUS" -> "badge--warning";
                default -> "badge--neutral";
            };
        }

        public String targetHref(boolean isTutor, boolean isAdmin) {
            if (isAdmin) {
                if (reportId != null) return "/admin/report-detail?id=" + reportId;
                return "/admin/dashboard";
            }
            if (reportId != null) {
                return "/reports/detail?id=" + reportId;
            }
            String type = notificationType == null ? "" : notificationType;
            return switch (type) {
                case "TUTOR_REVIEW" -> isTutor ? "/tutor/my-profile" : null;
                case "OFFERING_REVIEW" -> isTutor ? "/tutor/manage" : null;
                case "JOB_REVIEW" -> !isTutor ? "/job/my-job" : null;
                case "REVIEW_CREATED", "REVIEW_UPDATED" -> isTutor ? "/contract/my" : "/order/history";
                case "REVIEW_MODERATED" -> !isTutor ? "/order/history" : "/tutor/my-profile";
                case "ACCOUNT_STATUS" -> "/account/profile";
                default -> orderId != null ? (isTutor ? "/tutor/manage#tm-tab-orders" : "/order/history") : null;
            };
        }
    }

    public boolean isEmpty() {
        return rows.isEmpty();
    }

    public int totalPages() {
        return (int) Math.max(1, (total + size - 1) / size);
    }

    public boolean hasPrevious() {
        return page > 0;
    }

    public boolean hasNext() {
        return page + 1 < totalPages();
    }
}
