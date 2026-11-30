package com.educonnect.moderation.client;

import com.educonnect.moderation.config.ModerationProperties;
import com.educonnect.moderation.domain.ModerationLabel;
import com.educonnect.moderation.domain.ModerationTargetType;
import com.educonnect.moderation.domain.ModerationTriageGroup;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * HTTP Client kết nối tới dịch vụ suy luận PhoBERT FastAPI trên VPS (hoặc local).
 * Hỗ trợ xác thực Bearer token, timeout ngắn và ngắt mạch tạm thời 30 giây cho luồng tự động
 * để khi dịch vụ AI ngoại tuyến thì giao diện quản trị vẫn phản hồi tức thời.
 */
@Component
@Profile("db-dev")
public class AiModerationClient {
    private static final Duration CIRCUIT_COOLDOWN = Duration.ofSeconds(30);

    private final ModerationProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final AtomicReference<Instant> circuitOpenUntil = new AtomicReference<>(Instant.EPOCH);

    public AiModerationClient(ModerationProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.getTimeoutMs()))
                .build();
    }

    public record HealthStatus(boolean online, String mode, String modelVersion, String message) {}

    public record Prediction(
            boolean success,
            ModerationTriageGroup triageGroup,
            ModerationLabel predictedLabel,
            BigDecimal cleanProb,
            BigDecimal offensiveProb,
            BigDecimal policyProb,
            String matchedRule,
            String reason,
            String suggestedRejectNote,
            String modelVersion,
            Integer latencyMs,
            String errorMessage) {

        public static Prediction failure(String errorMessage) {
            return new Prediction(false, ModerationTriageGroup.UNANALYZED, null,
                    null, null, null, null, null, null, null, null, errorMessage);
        }
    }

    public boolean isAutoCallAllowed() {
        return properties.isEnabled() && Instant.now().isAfter(circuitOpenUntil.get());
    }

    public HealthStatus checkHealth() {
        if (!properties.isEnabled()) {
            return new HealthStatus(false, "disabled", null, "Đã tắt kết nối AI trong cấu hình.");
        }
        try {
            HttpRequest.Builder req = HttpRequest.newBuilder()
                    .uri(URI.create(normalizedBaseUrl() + "/health"))
                    .timeout(Duration.ofMillis(properties.getTimeoutMs()))
                    .header("Accept", "application/json")
                    .GET();
            addAuthHeader(req);
            HttpResponse<String> res = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (res.statusCode() >= 200 && res.statusCode() < 300) {
                circuitOpenUntil.set(Instant.EPOCH);
                JsonNode root = objectMapper.readTree(res.body());
                String mode = text(root, "mode", "ready");
                String modelVer = text(root, "model_version", "unknown");
                return new HealthStatus(true, mode, modelVer, "Đang kết nối");
            }
            return new HealthStatus(false, "error", null, "HTTP " + res.statusCode());
        } catch (Exception ex) {
            return new HealthStatus(false, "offline", null, ex.getClass().getSimpleName());
        }
    }

    public Prediction predict(ModerationTargetType targetType,
                              Long targetId,
                              Long contentVersion,
                              String title,
                              String body,
                              String extraText,
                              boolean manualAction) {
        if (!properties.isEnabled()) {
            return Prediction.failure("Chức năng AI đang tắt trong cấu hình.");
        }
        if (!manualAction && !isAutoCallAllowed()) {
            return Prediction.failure("Dịch vụ AI tạm ngắt mạch sau lần kết nối lỗi gần nhất.");
        }

        long started = System.nanoTime();
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("target_type", targetType.name());
            payload.put("target_id", targetId);
            payload.put("content_version", contentVersion);
            payload.put("title", title == null ? "" : title);
            payload.put("body", body == null ? "" : body);
            payload.put("extra_text", extraText == null ? "" : extraText);

            String jsonBody = objectMapper.writeValueAsString(payload);
            HttpRequest.Builder req = HttpRequest.newBuilder()
                    .uri(URI.create(normalizedBaseUrl() + "/moderate/text"))
                    .timeout(Duration.ofMillis(properties.getTimeoutMs()))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
            addAuthHeader(req);

            HttpResponse<String> res = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int elapsedMs = (int) ((System.nanoTime() - started) / 1_000_000L);
            if (res.statusCode() < 200 || res.statusCode() >= 300) {
                circuitOpenUntil.set(Instant.now().plus(CIRCUIT_COOLDOWN));
                return Prediction.failure("Dịch vụ AI trả mã lỗi HTTP " + res.statusCode());
            }

            circuitOpenUntil.set(Instant.EPOCH);
            JsonNode root = objectMapper.readTree(res.body());
            ModerationTriageGroup triage = parseTriage(text(root, "triage_group", "NEEDS_REVIEW"));
            ModerationLabel label = parseLabel(text(root, "predicted_label", null));
            JsonNode probs = root.path("probabilities");
            BigDecimal cleanP = prob(probs, "CLEAN", root.path("clean_prob"));
            BigDecimal offP = prob(probs, "OFFENSIVE", root.path("offensive_prob"));
            BigDecimal polP = prob(probs, "POLICY_VIOLATION", root.path("policy_prob"));
            String matchedRule = text(root, "matched_rule", null);
            String reason = text(root, "reason", null);
            String rejectNote = text(root, "suggested_reject_note", null);
            String modelVersion = text(root, "model_version", "phobert-v1");
            Integer latency = root.hasNonNull("latency_ms") ? root.get("latency_ms").asInt(elapsedMs) : elapsedMs;

            return new Prediction(
                    true,
                    triage,
                    label,
                    cleanP,
                    offP,
                    polP,
                    matchedRule,
                    reason,
                    rejectNote,
                    modelVersion,
                    latency,
                    null);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            circuitOpenUntil.set(Instant.now().plus(CIRCUIT_COOLDOWN));
            return Prediction.failure("Yêu cầu phân tích AI bị gián đoạn.");
        } catch (Exception ex) {
            circuitOpenUntil.set(Instant.now().plus(CIRCUIT_COOLDOWN));
            return Prediction.failure("Không kết nối được dịch vụ AI (" + ex.getClass().getSimpleName() + ").");
        }
    }

    private String normalizedBaseUrl() {
        String raw = properties.getBaseUrl() == null ? "http://127.0.0.1:8090" : properties.getBaseUrl().strip();
        while (raw.endsWith("/")) {
            raw = raw.substring(0, raw.length() - 1);
        }
        return raw;
    }

    private void addAuthHeader(HttpRequest.Builder req) {
        String key = properties.getApiKey();
        if (key != null && !key.isBlank()) {
            req.header("Authorization", "Bearer " + key.strip());
        }
    }

    private static String text(JsonNode node, String field, String fallback) {
        if (node == null || !node.hasNonNull(field)) return fallback;
        String val = node.get(field).asText("").strip();
        return val.isEmpty() ? fallback : val;
    }

    private static ModerationTriageGroup parseTriage(String raw) {
        if (raw == null) return ModerationTriageGroup.NEEDS_REVIEW;
        try {
            return ModerationTriageGroup.valueOf(raw.strip().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return ModerationTriageGroup.NEEDS_REVIEW;
        }
    }

    private static ModerationLabel parseLabel(String raw) {
        if (raw == null) return null;
        try {
            return ModerationLabel.valueOf(raw.strip().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static BigDecimal prob(JsonNode probs, String key, JsonNode fallbackNode) {
        JsonNode target = (probs != null && probs.hasNonNull(key)) ? probs.get(key) : fallbackNode;
        if (target == null || target.isNull() || target.isMissingNode() || !target.isNumber()) {
            return null;
        }
        double v = Math.max(0.0, Math.min(1.0, target.asDouble()));
        return BigDecimal.valueOf(v).setScale(5, RoundingMode.HALF_UP);
    }
}
