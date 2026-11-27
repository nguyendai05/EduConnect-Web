package com.educonnect.moderation.repository;

import com.educonnect.moderation.domain.ModerationLabel;
import com.educonnect.moderation.domain.ModerationTargetType;
import com.educonnect.moderation.domain.ModerationTriageGroup;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Kho lưu trữ JDBC cho bảng {@code ai_moderation_results} (V11).
 * Dùng JdbcTemplate (giống V4 pending_registrations) để thao tác upsert nguyên tử và giữ sạch tập JPA Entity nền.
 */
@Repository
@Profile("db-dev")
public class AiModerationRepository {
    private final JdbcTemplate jdbc;

    public AiModerationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record StoredResult(
            Long id,
            ModerationTargetType targetType,
            Long targetId,
            Long contentVersion,
            String contentHash,
            String status,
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
            Instant analyzedAt) {}

    public void upsert(StoredResult r) {
        jdbc.update("""
                INSERT INTO ai_moderation_results (
                    target_type, target_id, content_version, content_hash, status, triage_group,
                    predicted_label, clean_prob, offensive_prob, policy_prob, matched_rule,
                    reason, suggested_reject_note, model_version, latency_ms, analyzed_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                    content_version = VALUES(content_version),
                    content_hash = VALUES(content_hash),
                    status = VALUES(status),
                    triage_group = VALUES(triage_group),
                    predicted_label = VALUES(predicted_label),
                    clean_prob = VALUES(clean_prob),
                    offensive_prob = VALUES(offensive_prob),
                    policy_prob = VALUES(policy_prob),
                    matched_rule = VALUES(matched_rule),
                    reason = VALUES(reason),
                    suggested_reject_note = VALUES(suggested_reject_note),
                    model_version = VALUES(model_version),
                    latency_ms = VALUES(latency_ms),
                    analyzed_at = VALUES(analyzed_at)
                """,
                r.targetType().name(),
                r.targetId(),
                r.contentVersion(),
                r.contentHash(),
                r.status(),
                r.triageGroup().name(),
                r.predictedLabel() == null ? null : r.predictedLabel().name(),
                r.cleanProb(),
                r.offensiveProb(),
                r.policyProb(),
                truncate(r.matchedRule(), 64),
                truncate(r.reason(), 500),
                truncate(r.suggestedRejectNote(), 500),
                truncate(r.modelVersion(), 80),
                r.latencyMs(),
                Timestamp.from(r.analyzedAt() == null ? Instant.now() : r.analyzedAt()));
    }

    public Optional<StoredResult> findByTarget(ModerationTargetType type, Long targetId) {
        if (type == null || targetId == null || targetId <= 0) return Optional.empty();
        List<StoredResult> rows = jdbc.query("""
                SELECT id, target_type, target_id, content_version, content_hash, status, triage_group,
                       predicted_label, clean_prob, offensive_prob, policy_prob, matched_rule,
                       reason, suggested_reject_note, model_version, latency_ms, analyzed_at
                  FROM ai_moderation_results
                 WHERE target_type = ? AND target_id = ?
                """, this::mapRow, type.name(), targetId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public Map<Long, StoredResult> findByTargets(ModerationTargetType type, Collection<Long> targetIds) {
        if (type == null || targetIds == null || targetIds.isEmpty()) return Map.of();
        List<Long> validIds = targetIds.stream().filter(id -> id != null && id > 0).distinct().toList();
        if (validIds.isEmpty()) return Map.of();

        String placeholders = String.join(",", validIds.stream().map(id -> "?").toList());
        Object[] args = new Object[validIds.size() + 1];
        args[0] = type.name();
        for (int i = 0; i < validIds.size(); i++) {
            args[i + 1] = validIds.get(i);
        }

        Map<Long, StoredResult> out = new LinkedHashMap<>();
        jdbc.query("""
                SELECT id, target_type, target_id, content_version, content_hash, status, triage_group,
                       predicted_label, clean_prob, offensive_prob, policy_prob, matched_rule,
                       reason, suggested_reject_note, model_version, latency_ms, analyzed_at
                  FROM ai_moderation_results
                 WHERE target_type = ? AND target_id IN (""" + placeholders + ")",
                rs -> {
                    StoredResult r = mapRow(rs, 0);
                    out.put(r.targetId(), r);
                },
                args);
        return out;
    }

    private StoredResult mapRow(ResultSet rs, int rowNum) throws SQLException {
        String rawLabel = rs.getString("predicted_label");
        ModerationLabel label = null;
        if (rawLabel != null && !rawLabel.isBlank()) {
            try {
                label = ModerationLabel.valueOf(rawLabel);
            } catch (IllegalArgumentException ignored) {
                label = null;
            }
        }
        ModerationTriageGroup triage;
        try {
            triage = ModerationTriageGroup.valueOf(rs.getString("triage_group"));
        } catch (Exception ignored) {
            triage = ModerationTriageGroup.UNANALYZED;
        }
        LocalDateTime analyzed = rs.getObject("analyzed_at", LocalDateTime.class);
        return new StoredResult(
                rs.getLong("id"),
                ModerationTargetType.valueOf(rs.getString("target_type")),
                rs.getLong("target_id"),
                rs.getLong("content_version"),
                rs.getString("content_hash"),
                rs.getString("status"),
                triage,
                label,
                rs.getBigDecimal("clean_prob"),
                rs.getBigDecimal("offensive_prob"),
                rs.getBigDecimal("policy_prob"),
                rs.getString("matched_rule"),
                rs.getString("reason"),
                rs.getString("suggested_reject_note"),
                rs.getString("model_version"),
                (Integer) rs.getObject("latency_ms"),
                analyzed == null ? Instant.EPOCH : analyzed.toInstant(ZoneOffset.UTC));
    }

    private static String truncate(String s, int max) {
        if (s == null || s.isBlank()) return null;
        String stripped = s.strip();
        return stripped.length() <= max ? stripped : stripped.substring(0, max - 1) + "…";
    }
}
