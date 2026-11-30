package com.educonnect.report.dto;

import com.educonnect.admin.domain.ReportReason;
import com.educonnect.admin.domain.ReportStatus;
import com.educonnect.common.util.DateLabels;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** DAI-05 (TC05): một trang hàng đợi báo cáo & tranh chấp của quản trị viên kèm bộ đếm theo trạng thái. */
public record ReportQueueDTO(
        List<Row> rows,
        int page,
        int size,
        long total,
        Map<ReportStatus, Long> counts,
        long totalCount,
        String status,
        String reason,
        String q
) {
    public record Row(
            Long id,
            String publicCode,
            ReportReason reasonCode,
            ReportStatus status,
            String description,
            Long reporterUserId,
            String reporterName,
            String reporterEmail,
            Long targetUserId,
            String targetName,
            String targetEmail,
            Long relatedContractId,
            String contractCode,
            String assignedAdminName,
            int evidenceCount,
            Instant createdAt,
            Instant resolvedAt
    ) {
        public String descriptionPreview() { return ReportLabels.preview(description, 120); }
        public String reasonLabel() { return ReportLabels.reasonLabel(reasonCode); }
        public String statusLabel() { return ReportLabels.statusLabel(status); }
        public String statusBadge() { return ReportLabels.statusBadge(status); }
        public String reporterInitials() { return ReportLabels.initials(reporterName); }
        public String createdLabel() { return DateLabels.vietnam(createdAt); }
    }

    public int totalPages() { return (int) Math.max(1, (total + size - 1) / size); }
    public boolean hasPrevious() { return page > 0; }
    public boolean hasNext() { return page + 1 < totalPages(); }
    public boolean isEmpty() { return rows == null || rows.isEmpty(); }
    public long count(ReportStatus key) { return counts == null ? 0L : counts.getOrDefault(key, 0L); }
    public long pendingCount() { return count(ReportStatus.OPEN) + count(ReportStatus.INVESTIGATING); }
    public boolean hasActiveFilters() {
        return (status != null && !"all".equals(status))
                || (reason != null && !reason.isBlank())
                || (q != null && !q.isBlank());
    }
}
