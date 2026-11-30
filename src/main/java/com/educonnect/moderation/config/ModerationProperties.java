package com.educonnect.moderation.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Cấu hình kết nối tới dịch vụ suy luận AI hỗ trợ duyệt nội dung (BS01). */
@Component
@ConfigurationProperties(prefix = "app.moderation")
public class ModerationProperties {
    private boolean enabled = true;
    private String baseUrl = "http://127.0.0.1:8090";
    private String apiKey = "";
    private int timeoutMs = 4000;
    private int scanLimit = 25;
    private boolean autoAnalyzeDetail = true;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public int getTimeoutMs() {
        return Math.max(500, timeoutMs);
    }

    public void setTimeoutMs(int timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    public int getScanLimit() {
        return Math.min(100, Math.max(1, scanLimit));
    }

    public void setScanLimit(int scanLimit) {
        this.scanLimit = scanLimit;
    }

    public boolean isAutoAnalyzeDetail() {
        return autoAnalyzeDetail;
    }

    public void setAutoAnalyzeDetail(boolean autoAnalyzeDetail) {
        this.autoAnalyzeDetail = autoAnalyzeDetail;
    }
}
