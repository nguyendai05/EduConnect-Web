package com.educonnect.moderation.dto;

import com.educonnect.common.util.DateLabels;
import com.educonnect.moderation.domain.ModerationLabel;
import com.educonnect.moderation.domain.ModerationTargetType;
import com.educonnect.moderation.domain.ModerationTriageGroup;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Locale;

/**
 * Thông tin hiển thị kết quả phân tích AI gắn với đúng một bản ghi (tin tìm gia sư / khóa học / hồ sơ gia sư).
 * Nếu phiên bản nội dung hiện tại khác phiên bản lúc AI phân tích, trạng thái hiển thị tự động hạ về UNANALYZED.
 */
public record ModerationBadgeDTO(
        ModerationTargetType targetType,
        Long targetId,
        Long entityVersion,
        boolean pendingReview,
        boolean versionFresh,
        boolean staleVersion,
        ModerationTriageGroup triageGroup,
        ModerationLabel predictedLabel,
        BigDecimal cleanProb,
        BigDecimal offensiveProb,
        BigDecimal policyProb,
        String matchedRule,
        String reason,
        String suggestedRejectNote,
        String modelVersion,
        Integer latencyMs,
        Instant analyzedAt) {

    public static ModerationBadgeDTO unanalyzed(ModerationTargetType type, Long id, Long version, boolean pending, boolean stale) {
        return new ModerationBadgeDTO(
                type,
                id,
                version == null ? 0L : version,
                pending,
                false,
                stale,
                ModerationTriageGroup.UNANALYZED,
                null,
                null,
                null,
                null,
                null,
                stale ? "Nội dung đã thay đổi kể từ lần phân tích trước; cần quét lại AI." : "Chưa có kết quả phân tích AI cho phiên bản hiện tại.",
                null,
                null,
                null,
                null);
    }

    public boolean eligibleForBulkApprove() {
        return pendingReview && versionFresh && triageGroup == ModerationTriageGroup.SAFE_TO_APPROVE;
    }

    public String selectionToken() {
        return targetId + ":" + (entityVersion == null ? 0L : entityVersion);
    }

    public String badgeText() {
        return triageGroup.label();
    }

    public String badgeClass() {
        return triageGroup.badgeClass();
    }

    public String pillClass() {
        return triageGroup.pillClass();
    }

    public String labelText() {
        return predictedLabel == null ? "—" : predictedLabel.label();
    }

    public String analyzedLabel() {
        return analyzedAt == null ? "—" : DateLabels.vietnam(analyzedAt);
    }

    public boolean hasProbabilities() {
        return versionFresh && cleanProb != null && offensiveProb != null && policyProb != null;
    }

    public String cleanPercent() {
        return formatPercent(cleanProb);
    }

    public String offensivePercent() {
        return formatPercent(offensiveProb);
    }

    public String policyPercent() {
        return formatPercent(policyProb);
    }

    public int cleanBarWidth() {
        return barWidth(cleanProb);
    }

    public int offensiveBarWidth() {
        return barWidth(offensiveProb);
    }

    public int policyBarWidth() {
        return barWidth(policyProb);
    }

    public String topConfidenceText() {
        if (!versionFresh) return "";
        BigDecimal top = switch (triageGroup) {
            case SAFE_TO_APPROVE -> cleanProb;
            case VIOLATION_SUSPECTED -> maxProb(offensiveProb, policyProb);
            default -> maxProb(cleanProb, maxProb(offensiveProb, policyProb));
        };
        return top == null ? "" : formatPercent(top);
    }

    private static BigDecimal maxProb(BigDecimal a, BigDecimal b) {
        if (a == null) return b;
        if (b == null) return a;
        return a.compareTo(b) >= 0 ? a : b;
    }

    private static String formatPercent(BigDecimal prob) {
        if (prob == null) return "0%";
        BigDecimal pct = prob.multiply(BigDecimal.valueOf(100)).setScale(1, RoundingMode.HALF_UP);
        return String.format(Locale.forLanguageTag("vi-VN"), "%.1f%%", pct.doubleValue());
    }

    private static int barWidth(BigDecimal prob) {
        if (prob == null) return 0;
        int pct = prob.multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.HALF_UP).intValue();
        return Math.max(0, Math.min(100, pct));
    }
}
