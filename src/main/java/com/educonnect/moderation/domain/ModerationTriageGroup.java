package com.educonnect.moderation.domain;

/** Bốn nhóm phân loại hàng đợi kiểm duyệt (human-in-the-loop triage) theo thiết kế BS01. */
public enum ModerationTriageGroup {
    SAFE_TO_APPROVE("Có thể duyệt", "badge--success", "ai-badge--safe"),
    NEEDS_REVIEW("Cần xem xét", "badge--warning", "ai-badge--review"),
    VIOLATION_SUSPECTED("Có dấu hiệu vi phạm", "badge--danger", "ai-badge--violation"),
    UNANALYZED("Chưa phân tích", "badge--neutral", "ai-badge--unanalyzed");

    private final String label;
    private final String badgeClass;
    private final String pillClass;

    ModerationTriageGroup(String label, String badgeClass, String pillClass) {
        this.label = label;
        this.badgeClass = badgeClass;
        this.pillClass = pillClass;
    }

    public String label() {
        return label;
    }

    public String badgeClass() {
        return badgeClass;
    }

    public String pillClass() {
        return pillClass;
    }
}
