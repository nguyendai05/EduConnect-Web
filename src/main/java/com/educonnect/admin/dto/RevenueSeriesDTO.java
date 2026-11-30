package com.educonnect.admin.dto;

import java.math.BigDecimal;
import java.util.List;

/** DAI-06 (BB10): chuỗi doanh thu / phí / số đợt giải ngân theo ngày cho biểu đồ cột. */
public record RevenueSeriesDTO(
        String metric,
        String metricLabel,
        String unit,
        String from,
        String to,
        boolean invalid,
        String invalidReason,
        BigDecimal total,
        List<Point> rows,
        List<ReleaseDay> dailyEvents) {

    public record Point(String key, String label, BigDecimal value) {}

    public record ReleaseDay(
            String key,
            String label,
            BigDecimal grossReleased,
            BigDecimal tutorNetReleased,
            BigDecimal platformFeeReleased,
            long count) {}

    public static RevenueSeriesDTO empty() {
        return new RevenueSeriesDTO(
                "tutorNetReleased",
                "Thực nhận gia sư",
                "đ",
                "",
                "",
                false,
                null,
                BigDecimal.ZERO,
                List.of(),
                List.of());
    }
}
