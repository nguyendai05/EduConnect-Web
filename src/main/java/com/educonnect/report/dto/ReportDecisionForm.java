package com.educonnect.report.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** DAI-05 (TC05): biểu mẫu xử lý báo cáo dành cho quản trị viên. */
public class ReportDecisionForm {
    @NotNull(message = "Thiếu thao tác xử lý.")
    @Pattern(regexp = "investigate|resolve|dismiss", message = "Thao tác xử lý không hợp lệ.")
    private String action;

    @Size(max = 1500, message = "Kết luận tối đa 1.500 ký tự.")
    private String resolution;

    @NotNull(message = "Thiếu phiên bản vụ việc, hãy tải lại trang.")
    private Long version;

    public String getAction() { return action; }
    public void setAction(String action) { this.action = action; }

    public String getResolution() { return resolution; }
    public void setResolution(String resolution) { this.resolution = resolution; }

    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }
}
