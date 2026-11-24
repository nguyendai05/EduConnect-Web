package com.educonnect.report.dto;

import java.math.BigDecimal;

/** DAI-05: thông tin chỉ đọc của hợp đồng và tiền ký quỹ liên quan tới báo cáo. */
public record ReportContractInfoDTO(
        Long contractId,
        String publicCode,
        String orderCode,
        String title,
        String contractStatus,
        BigDecimal totalAmount,
        BigDecimal heldAmount,
        BigDecimal releasedAmount
) {
    public String contractStatusLabel() {
        if (contractStatus == null) return "Không xác định";
        return switch (contractStatus) {
            case "AWAITING_PAYMENT" -> "Chờ thanh toán";
            case "ACTIVE" -> "Đang thực hiện";
            case "COMPLETED" -> "Đã hoàn thành";
            case "CANCELLATION_PENDING" -> "Đang chờ hủy";
            case "CANCELLED" -> "Đã hủy";
            default -> contractStatus;
        };
    }

    public String formattedTotal() { return ReportLabels.vnd(totalAmount); }
    public String formattedHeld() { return ReportLabels.vnd(heldAmount); }
    public String formattedReleased() { return ReportLabels.vnd(releasedAmount); }
    public boolean hasHeldEscrow() { return heldAmount != null && heldAmount.signum() > 0; }
    public boolean refundable() { return "ACTIVE".equals(contractStatus) && hasHeldEscrow(); }
}
