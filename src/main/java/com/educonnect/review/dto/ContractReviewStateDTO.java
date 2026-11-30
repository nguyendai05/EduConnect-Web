package com.educonnect.review.dto;

/** DAI-04 (TC04): trạng thái đánh giá hiển thị trong chi tiết hợp đồng (học viên hoặc gia sư). */
public record ContractReviewStateDTO(
        Long contractId,
        boolean visible,
        boolean viewerIsLearner,
        boolean eligible,
        String ineligibleReason,
        ReviewItemDTO existing) {

    public static ContractReviewStateDTO empty() {
        return new ContractReviewStateDTO(null, false, false, false, null, null);
    }
}
