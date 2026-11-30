package com.educonnect.moderation.dto;

import java.util.List;

/** Kết quả xử lý duyệt nhanh hàng loạt có sự giám sát của quản trị viên (human-in-the-loop). */
public record BulkApproveResultDTO(
        int requestedCount,
        int approvedCount,
        int skippedCount,
        List<String> skippedReasons) {

    public String summaryMessage(String targetLabel) {
        StringBuilder sb = new StringBuilder();
        sb.append("Đã duyệt công khai ").append(approvedCount).append(" ").append(targetLabel.toLowerCase());
        if (skippedCount > 0) {
            sb.append("; bỏ qua ").append(skippedCount).append(" mục không còn đủ điều kiện an toàn");
            if (!skippedReasons.isEmpty()) {
                sb.append(" (").append(skippedReasons.get(0)).append(")");
            }
        }
        sb.append(".");
        return sb.toString();
    }
}
