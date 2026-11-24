package com.educonnect.report.dto;

import java.util.List;

/** DAI-05: dữ liệu hiển thị khối báo cáo trên chi tiết hợp đồng hoặc hồ sơ gia sư. */
public record ContractReportPanelDTO(
        Long contractId,
        String contractCode,
        Long counterpartyId,
        String counterpartyName,
        String counterpartyRoleLabel,
        boolean visible,
        boolean canReport,
        List<MyReportsDTO.Item> existingReports
) {
    public static ContractReportPanelDTO empty() {
        return new ContractReportPanelDTO(null, null, null, null, null, false, false, List.of());
    }
}
