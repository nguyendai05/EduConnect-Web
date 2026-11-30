package com.educonnect.review.dto;

import java.util.List;

/** DAI-04 (TC04, A08): khối tổng hợp và danh sách đánh giá công khai có phân trang. */
public record ReviewSectionDTO(
        RatingAggregateDTO summary,
        List<ReviewItemDTO> items,
        int page,
        int pageSize,
        long totalElements) {

    public static ReviewSectionDTO empty() {
        return new ReviewSectionDTO(RatingAggregateDTO.empty(), List.of(), 0, 5, 0L);
    }

    public int totalPages() {
        if (totalElements <= 0L || pageSize <= 0) return 0;
        return (int) ((totalElements + pageSize - 1L) / pageSize);
    }

    public boolean hasPrevious() {
        return page > 0;
    }

    public boolean hasNext() {
        return page + 1 < totalPages();
    }
}
