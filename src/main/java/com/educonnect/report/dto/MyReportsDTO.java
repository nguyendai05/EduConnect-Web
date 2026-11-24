package com.educonnect.report.dto;

import com.educonnect.admin.domain.ReportReason;
import com.educonnect.admin.domain.ReportStatus;
import com.educonnect.common.util.DateLabels;

import java.time.Instant;
import java.util.List;

/** DAI-05 (A09): danh sách báo cáo của người gửi và các đối tượng hợp đồng có thể chọn nhanh khi báo cáo. */
public record MyReportsDTO(
        List<Item> rows,
        int page,
        int size,
        long total,
        List<TargetOption> contractTargets
) {
    public record Item(
            Long id,
            String publicCode,
            ReportReason reasonCode,
            ReportStatus status,
            String description,
            Long targetUserId,
            String targetName,
            Long relatedContractId,
            String contractCode,
            int evidenceCount,
            String resolution,
            Instant createdAt,
            Instant resolvedAt
    ) {
        public String descriptionPreview() { return ReportLabels.preview(description, 140); }
        public String reasonLabel() { return ReportLabels.reasonLabel(reasonCode); }
        public String statusLabel() { return ReportLabels.statusLabel(status); }
        public String statusBadge() { return ReportLabels.statusBadge(status); }
        public String createdLabel() { return DateLabels.vietnam(createdAt); }
        public String resolvedLabel() { return DateLabels.vietnam(resolvedAt); }
        public boolean isTerminal() { return status == ReportStatus.RESOLVED || status == ReportStatus.DISMISSED; }
    }

    public record TargetOption(
            Long contractId,
            String contractCode,
            String courseTitle,
            Long targetUserId,
            String targetName,
            String counterpartyRole
    ) {
        public String optionLabel() {
            return contractCode + " · " + targetName + " (" + counterpartyRole + ") — " + courseTitle;
        }
    }

    public int totalPages() { return (int) Math.max(1, (total + size - 1) / size); }
    public boolean hasPrevious() { return page > 0; }
    public boolean hasNext() { return page + 1 < totalPages(); }
    public boolean isEmpty() { return rows == null || rows.isEmpty(); }
}
