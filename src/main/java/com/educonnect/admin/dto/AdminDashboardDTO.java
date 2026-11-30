package com.educonnect.admin.dto;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;

/** DAI-06 (BB10, BB11): dữ liệu trang Tổng quan quản trị (/admin/dashboard). */
public record AdminDashboardDTO(
        String asOfLabel,
        String asOfTimeLabel,
        int urgentQueueCount,
        List<QueueItem> queues,
        List<MetricCard> operations,
        List<MetricCard> finance,
        String from,
        String to,
        String metric,
        RevenueSeriesDTO revenueSeries,
        List<OrderStatusCountDTO> orderStatuses,
        List<EscrowMixItem> escrowMix,
        BigDecimal escrowMixTotal,
        List<IntegrityCheck> integrityChecks,
        int integrityPassed,
        List<ServiceStatus> services,
        List<AuditLogDTO.Row> recentActivities,
        String dailyEventsJson,
        String seriesJson,
        String orderStatusesJson,
        String sidebarCountsJson) {

    private static final Locale VI_VN = Locale.forLanguageTag("vi-VN");

    public static String formatVnd(BigDecimal amount) {
        BigDecimal safe = amount == null ? BigDecimal.ZERO : amount;
        NumberFormat nf = NumberFormat.getNumberInstance(VI_VN);
        nf.setMaximumFractionDigits(0);
        return nf.format(safe) + " ₫";
    }

    public static String formatCount(long count) {
        NumberFormat nf = NumberFormat.getNumberInstance(VI_VN);
        return nf.format(count);
    }

    public String formattedEscrowMixTotal() {
        return formatVnd(escrowMixTotal);
    }

    public String escrowMixSummary() {
        if (escrowMix == null || escrowMix.isEmpty()) {
            return "Chưa có dữ liệu dòng tiền ký quỹ.";
        }
        String parts = escrowMix.stream()
                .map(item -> item.label().toLowerCase(VI_VN) + " " + item.formattedValue() + " (" + item.percentLabel() + ")")
                .reduce((a, b) -> a + "; " + b)
                .orElse("");
        return "Mô tả dữ liệu: trên tổng " + formattedEscrowMixTotal() + " dòng tiền, " + parts + ".";
    }

    public String revenueSeriesSummary() {
        if (revenueSeries == null) {
            return "Không có dữ liệu.";
        }
        if (revenueSeries.invalid()) {
            return "Khoảng ngày không hợp lệ: ngày bắt đầu phải trước hoặc bằng ngày kết thúc.";
        }
        if (revenueSeries.rows() == null || revenueSeries.rows().isEmpty()) {
            return "Mô tả dữ liệu: không có đợt giải ngân trong khoảng ngày đã chọn.";
        }
        String detail = revenueSeries.rows().stream()
                .map(r -> r.label() + " " + ("buổi".equals(revenueSeries.unit())
                        ? formatCount(r.value().longValue()) + " buổi"
                        : formatVnd(r.value())))
                .reduce((a, b) -> a + "; " + b)
                .orElse("không có dữ liệu");
        return "Mô tả dữ liệu: " + detail + ".";
    }

    public long totalOrders() {
        return orderStatuses == null ? 0L : orderStatuses.stream().mapToLong(OrderStatusCountDTO::count).sum();
    }

    public record QueueItem(
            String key,
            String title,
            String icon,
            long count,
            String countUnit,
            String badgeLabel,
            String badgeTone,
            String meta,
            String reason,
            boolean urgent,
            String href,
            String linkLabel) {

        public String formattedCount() {
            return formatCount(count) + " " + countUnit;
        }

        public String badgeClass() {
            return "badge--" + (badgeTone == null || badgeTone.isBlank() ? "neutral" : badgeTone);
        }
    }

    public record MetricCard(
            String key,
            String label,
            String icon,
            String kind,
            BigDecimal value,
            String unit,
            String tone,
            String note,
            String badgeLabel,
            String badgeTone,
            String href,
            String linkLabel) {

        public boolean isMoney() {
            return "money".equals(kind);
        }

        public String formattedValue() {
            if (isMoney()) {
                return formatVnd(value);
            }
            return formatCount(value == null ? 0L : value.longValue());
        }

        public String cardToneClass() {
            return tone == null || tone.isBlank() ? "" : "stat-card--" + tone;
        }

        public String valueToneClass() {
            return tone != null && !tone.isBlank() && !"danger".equals(tone) ? "stat-card__value--neutral" : "";
        }

        public String badgeClass() {
            return "badge--" + (badgeTone == null || badgeTone.isBlank() ? "neutral" : badgeTone);
        }
    }

    public record EscrowMixItem(
            String key,
            String label,
            BigDecimal value,
            BigDecimal total) {

        public String formattedValue() {
            return formatVnd(value);
        }

        public double sharePercent() {
            if (total == null || total.signum() <= 0 || value == null || value.signum() <= 0) {
                return 0.0;
            }
            return value.multiply(BigDecimal.valueOf(100))
                    .divide(total, 2, RoundingMode.HALF_UP)
                    .doubleValue();
        }

        public String widthStyle() {
            return String.format(Locale.US, "width: %.2f%%", sharePercent());
        }

        public String percentLabel() {
            if (total == null || total.signum() <= 0 || value == null || value.signum() <= 0) {
                return "0%";
            }
            BigDecimal pct = value.multiply(BigDecimal.valueOf(100)).divide(total, 1, RoundingMode.HALF_UP);
            return pct.stripTrailingZeros().toPlainString().replace('.', ',') + "%";
        }
    }

    public record IntegrityCheck(
            String title,
            String badgeLabel,
            String badgeTone,
            String description,
            String value) {

        public boolean passed() {
            return "success".equals(badgeTone);
        }

        public String badgeClass() {
            return "badge--" + (badgeTone == null || badgeTone.isBlank() ? "neutral" : badgeTone);
        }
    }

    public record ServiceStatus(
            String label,
            String badgeLabel,
            String badgeTone,
            boolean ok) {

        public String badgeClass() {
            return "badge--" + (badgeTone == null || badgeTone.isBlank() ? "neutral" : badgeTone);
        }
    }
}
