package com.educonnect.report.dto;

import jakarta.validation.constraints.Size;

/** DAI-05 (A09): dữ liệu gửi báo cáo vi phạm từ học viên hoặc gia sư. */
public class ReportCreateForm {
    private Long targetUserId;
    private Long relatedContractId;
    private String reasonCode;

    @Size(max = 2000, message = "Mô tả chi tiết tối đa 2.000 ký tự.")
    private String description;

    private String returnTo;

    public Long getTargetUserId() { return targetUserId; }
    public void setTargetUserId(Long targetUserId) { this.targetUserId = targetUserId; }

    public Long getRelatedContractId() { return relatedContractId; }
    public void setRelatedContractId(Long relatedContractId) { this.relatedContractId = relatedContractId; }

    public String getReasonCode() { return reasonCode; }
    public void setReasonCode(String reasonCode) { this.reasonCode = reasonCode; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public String getReturnTo() { return returnTo; }
    public void setReturnTo(String returnTo) { this.returnTo = returnTo; }
}
