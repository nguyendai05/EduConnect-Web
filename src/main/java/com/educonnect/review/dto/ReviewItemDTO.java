package com.educonnect.review.dto;

import com.educonnect.common.util.DateLabels;

import java.time.Instant;
import java.util.Locale;

/** DAI-04 (TC04, A08): một bản ghi đánh giá đã lọc trường công khai an toàn (không lộ email/SĐT). */
public record ReviewItemDTO(
        Long id,
        Long contractId,
        String reviewerName,
        int rating,
        String comment,
        String courseTitle,
        Instant createdAt,
        boolean hidden) {

    public String createdLabel() {
        return DateLabels.vietnam(createdAt);
    }

    public String initials() {
        if (reviewerName == null || reviewerName.isBlank()) return "HV";
        String[] parts = reviewerName.strip().split("\\s+");
        if (parts.length == 1) {
            return parts[0].substring(0, Math.min(2, parts[0].length())).toUpperCase(Locale.ROOT);
        }
        String first = parts[0].substring(0, 1);
        String last = parts[parts.length - 1].substring(0, 1);
        return (first + last).toUpperCase(Locale.ROOT);
    }

    public String starsVisual() {
        int clamped = Math.max(0, Math.min(5, rating));
        return "★".repeat(clamped) + "☆".repeat(5 - clamped);
    }

    public String ratingLabel() {
        return rating + " / 5 sao";
    }
}
