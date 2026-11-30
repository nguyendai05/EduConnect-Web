-- BS01: Kết quả phân tích AI hỗ trợ duyệt tin tìm gia sư, khóa học và hồ sơ gia sư (PhoBERT + luật tiền xử lý).
CREATE TABLE ai_moderation_results (
    id BIGINT NOT NULL AUTO_INCREMENT,
    target_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    target_id BIGINT NOT NULL,
    content_version BIGINT NOT NULL,
    content_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    triage_group VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    predicted_label VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    clean_prob DECIMAL(6,5) NULL,
    offensive_prob DECIMAL(6,5) NULL,
    policy_prob DECIMAL(6,5) NULL,
    matched_rule VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    reason VARCHAR(500) NULL,
    suggested_reject_note VARCHAR(500) NULL,
    model_version VARCHAR(80) CHARACTER SET ascii COLLATE ascii_bin NULL,
    latency_ms INT NULL,
    analyzed_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uq_ai_moderation_target UNIQUE (target_type, target_id),
    CONSTRAINT ck_ai_mod_target_type CHECK (target_type IN ('JOB_POST', 'OFFERING', 'TUTOR_PROFILE')),
    CONSTRAINT ck_ai_mod_status CHECK (status IN ('ANALYZED', 'FAILED')),
    CONSTRAINT ck_ai_mod_triage CHECK (triage_group IN ('SAFE_TO_APPROVE', 'NEEDS_REVIEW', 'VIOLATION_SUSPECTED', 'UNANALYZED')),
    CONSTRAINT ck_ai_mod_label CHECK (predicted_label IS NULL OR predicted_label IN ('CLEAN', 'OFFENSIVE', 'POLICY_VIOLATION')),
    CONSTRAINT ck_ai_mod_probs CHECK (
        (clean_prob IS NULL OR (clean_prob >= 0 AND clean_prob <= 1))
        AND (offensive_prob IS NULL OR (offensive_prob >= 0 AND offensive_prob <= 1))
        AND (policy_prob IS NULL OR (policy_prob >= 0 AND policy_prob <= 1))
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE INDEX idx_ai_mod_queue ON ai_moderation_results (target_type, triage_group, analyzed_at);
