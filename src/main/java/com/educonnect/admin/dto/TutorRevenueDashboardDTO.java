package com.educonnect.admin.dto;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;

/** DAI-06 (A11, BB10, BB11): dữ liệu tab Doanh thu của gia sư trên /tutor/manage. */
public record TutorRevenueDashboardDTO(
        BigDecimal grossReleased,
        BigDecimal tutorNetReleased,
        BigDecimal platformFeeReleased,
        String feeRateLabel,
        BigDecimal escrowHeld,
        BigDecimal plannedNet,
        BigDecimal refundedGross,
        BigDecimal walletAvailable,
        String from,
        String to,
        String metric,
        RevenueSeriesDTO series,
        List<OrderStatusCountDTO> orderStatuses,
        String dailyEventsJson,
        String seriesJson,
        String orderStatusesJson) {

    private static final Locale VI_VN = Locale.forLanguageTag("vi-VN");

    public static String formatVnd(BigDecimal amount) {
        BigDecimal safe = amount == null ? BigDecimal.ZERO : amount;
        NumberFormat nf = NumberFormat.getNumberInstance(VI_VN);
        nf.setMaximumFractionDigits(0);
        return nf.format(safe) + " ₫";
    }

    public static String formatNumber(BigDecimal amount) {
        BigDecimal safe = amount == null ? BigDecimal.ZERO : amount;
        NumberFormat nf = NumberFormat.getNumberInstance(VI_VN);
        nf.setMaximumFractionDigits(0);
        return nf.format(safe);
    }

    public String grossReleasedLabel() { return formatNumber(grossReleased); }
    public String tutorNetReleasedLabel() { return formatNumber(tutorNetReleased); }
    public String platformFeeReleasedLabel() { return formatNumber(platformFeeReleased); }
    public String escrowHeldLabel() { return formatNumber(escrowHeld); }
    public String plannedNetLabel() { return formatNumber(plannedNet); }
    public String refundedGrossLabel() { return formatNumber(refundedGross); }
    public String walletAvailableLabel() { return formatNumber(walletAvailable); }

    public long totalOrders() {
        return orderStatuses == null ? 0L : orderStatuses.stream().mapToLong(OrderStatusCountDTO::count).sum();
    }

    public static TutorRevenueDashboardDTO empty() {
        return new TutorRevenueDashboardDTO(
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                "10% (theo hợp đồng)",
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                "2026-05-01",
                "2026-11-30",
                "tutorNetReleased",
                RevenueSeriesDTO.empty(),
                List.of(),
                "[]",
                "{}",
                "[]");
    }
}
