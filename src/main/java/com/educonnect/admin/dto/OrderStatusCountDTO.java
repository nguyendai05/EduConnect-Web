package com.educonnect.admin.dto;

/** DAI-06 (BB11): lát cắt phân bố trạng thái đơn đăng ký dùng cho biểu đồ tròn. */
public record OrderStatusCountDTO(
        String key,
        String label,
        long count) {
}
