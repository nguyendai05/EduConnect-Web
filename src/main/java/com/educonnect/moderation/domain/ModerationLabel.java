package com.educonnect.moderation.domain;

/** Ba nhãn phân loại nội dung tiếng Việt của mô hình PhoBERT trong BS01. */
public enum ModerationLabel {
    CLEAN("Hợp lệ"),
    OFFENSIVE("Ngôn từ xúc phạm / công kích"),
    POLICY_VIOLATION("Vi phạm chính sách / kéo giao dịch ngoài sàn");

    private final String label;

    ModerationLabel(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
