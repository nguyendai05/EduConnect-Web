package com.educonnect.report.dto;

import com.educonnect.admin.domain.ReportReason;
import com.educonnect.admin.domain.ReportStatus;
import com.educonnect.common.util.DateLabels;

import java.time.Instant;
import java.util.List;

/** DAI-05: chi tiết báo cáo dùng cho màn hình quản trị và trang theo dõi của người gửi. */
public record ReportDetailDTO(
        Long id,
        String publicCode,
        ReportReason reasonCode,
        ReportStatus status,
        String description,
        Long reporterUserId,
        String reporterName,
        String reporterEmail,
        String reporterRoleLabel,
        Long targetUserId,
        String targetName,
        String targetEmail,
        String targetRoleLabel,
        ReportContractInfoDTO contract,
        List<ReportEvidenceDTO> evidence,
        Long assignedAdminId,
        String assignedAdminName,
        String resolution,
        Long resolvedBy,
        String resolvedByName,
        Instant resolvedAt,
        Long version,
        Instant createdAt
) {
    public boolean isOpen() { return status == ReportStatus.OPEN; }
    public boolean isInvestigating() { return status == ReportStatus.INVESTIGATING; }
    public boolean isTerminal() { return status == ReportStatus.RESOLVED || status == ReportStatus.DISMISSED; }
    public boolean canInvestigate() { return isOpen(); }
    public boolean canDecide() { return !isTerminal(); }
    public String reasonLabel() { return ReportLabels.reasonLabel(reasonCode); }
    public String statusLabel() { return ReportLabels.statusLabel(status); }
    public String statusBadge() { return ReportLabels.statusBadge(status); }
    public String reporterInitials() { return ReportLabels.initials(reporterName); }
    public String targetInitials() { return ReportLabels.initials(targetName); }
    public String createdLabel() { return DateLabels.vietnam(createdAt); }
    public String resolvedLabel() { return DateLabels.vietnam(resolvedAt); }
}
