package com.educonnect.moderation.dto;

import com.educonnect.moderation.domain.ModerationTargetType;

/** Thống kê tóm tắt 4 nhóm phân loại AI cho các bản ghi đang hiển thị trên một trang hàng đợi. */
public record ModerationQueueSummaryDTO(
        ModerationTargetType targetType,
        boolean aiEnabled,
        boolean pendingView,
        int totalRows,
        int safeCount,
        int needsReviewCount,
        int violationCount,
        int unanalyzedCount,
        int bulkEligibleCount,
        String activeModelVersion) {

    public boolean hasUnanalyzedPending() {
        return pendingView && unanalyzedCount > 0;
    }

    public boolean canBulkApprove() {
        return pendingView && bulkEligibleCount > 0;
    }
}
