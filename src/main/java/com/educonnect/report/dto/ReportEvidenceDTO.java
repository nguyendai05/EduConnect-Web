package com.educonnect.report.dto;

import com.educonnect.common.util.DateLabels;

import java.time.Instant;
import java.util.Locale;

/** DAI-05: tệp minh chứng riêng tư đính kèm báo cáo. */
public record ReportEvidenceDTO(
        Long fileId,
        String originalName,
        String mimeType,
        long byteSize,
        Instant uploadedAt
) {
    public String kind() {
        if ("application/pdf".equalsIgnoreCase(mimeType)) return "PDF";
        if ("image/png".equalsIgnoreCase(mimeType)) return "PNG";
        return "JPG";
    }

    public boolean isImage() {
        return mimeType != null && mimeType.toLowerCase(Locale.ROOT).startsWith("image/");
    }

    public String sizeLabel() {
        if (byteSize >= 1024 * 1024) {
            return String.format(Locale.US, "%.1f MB", byteSize / (1024.0 * 1024.0));
        }
        return Math.max(1L, Math.round(byteSize / 1024.0)) + " KB";
    }

    public String uploadedLabel() {
        return DateLabels.vietnam(uploadedAt);
    }
}
