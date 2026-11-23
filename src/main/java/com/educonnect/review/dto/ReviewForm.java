package com.educonnect.review.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** DAI-04 (TC04): dữ liệu biểu mẫu học viên gửi đánh giá cho hợp đồng đã hoàn thành. */
public class ReviewForm {
    @NotNull(message = "Thiếu mã hợp đồng cần đánh giá.")
    private Long contractId;

    @NotNull(message = "Vui lòng chọn số sao từ 1 đến 5.")
    @Min(value = 1, message = "Số sao đánh giá tối thiểu là 1.")
    @Max(value = 5, message = "Số sao đánh giá tối đa là 5.")
    private Integer rating;

    @NotBlank(message = "Vui lòng nhập nhận xét sau khóa học.")
    @Size(min = 10, max = 1000, message = "Nhận xét cần từ 10 đến 1000 ký tự.")
    private String comment;

    public Long getContractId() { return contractId; }
    public void setContractId(Long contractId) { this.contractId = contractId; }

    public Integer getRating() { return rating; }
    public void setRating(Integer rating) { this.rating = rating; }

    public String getComment() { return comment; }
    public void setComment(String comment) { this.comment = comment; }
}
