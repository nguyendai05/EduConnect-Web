package com.educonnect.review.dto;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;

/**
 * DAI-04 (TC04, hợp đồng bàn giao A08): tổng hợp điểm đánh giá công khai của gia sư hoặc khóa học.
 * Chỉ tính các đánh giá ở trạng thái PUBLISHED; an toàn khi chưa có đánh giá (totalReviews = 0).
 */
public record RatingAggregateDTO(
        BigDecimal averageRating,
        long totalReviews,
        long fiveStar,
        long fourStar,
        long threeStar,
        long twoStar,
        long oneStar) {

    private static final Locale VI = Locale.forLanguageTag("vi-VN");

    public static RatingAggregateDTO empty() {
        return new RatingAggregateDTO(BigDecimal.ZERO.setScale(1, RoundingMode.HALF_UP), 0L, 0L, 0L, 0L, 0L, 0L);
    }

    public static RatingAggregateDTO of(long five, long four, long three, long two, long one) {
        long f5 = Math.max(0L, five);
        long f4 = Math.max(0L, four);
        long f3 = Math.max(0L, three);
        long f2 = Math.max(0L, two);
        long f1 = Math.max(0L, one);
        long total = f5 + f4 + f3 + f2 + f1;
        if (total == 0L) return empty();
        long weighted = f5 * 5L + f4 * 4L + f3 * 3L + f2 * 2L + f1;
        BigDecimal avg = BigDecimal.valueOf(weighted).divide(BigDecimal.valueOf(total), 1, RoundingMode.HALF_UP);
        return new RatingAggregateDTO(avg, total, f5, f4, f3, f2, f1);
    }

    public boolean hasReviews() {
        return totalReviews > 0L;
    }

    public String formattedAverage() {
        DecimalFormat fmt = new DecimalFormat("0.0", DecimalFormatSymbols.getInstance(VI));
        BigDecimal safe = averageRating == null ? BigDecimal.ZERO : averageRating;
        return fmt.format(safe);
    }

    public long countFor(int star) {
        return switch (star) {
            case 5 -> fiveStar;
            case 4 -> fourStar;
            case 3 -> threeStar;
            case 2 -> twoStar;
            case 1 -> oneStar;
            default -> 0L;
        };
    }

    public int percentFor(int star) {
        if (totalReviews <= 0L) return 0;
        long count = countFor(star);
        return (int) Math.round((count * 100.0) / totalReviews);
    }

    public String starsVisual() {
        if (!hasReviews() || averageRating == null) return "☆☆☆☆☆";
        int rounded = Math.max(0, Math.min(5, averageRating.setScale(0, RoundingMode.HALF_UP).intValue()));
        return "★".repeat(rounded) + "☆".repeat(5 - rounded);
    }

    public String summaryBadgeText() {
        if (!hasReviews()) return "Chưa có đánh giá";
        return formattedAverage() + " ★ (" + totalReviews + " đánh giá)";
    }
}
