package com.educonnect.moderation.domain;

/** Ba đối tượng kiểm duyệt hai chiều (Học viên & Gia sư) thuộc phạm vi BS01. */
public enum ModerationTargetType {
    JOB_POST("Tin tìm gia sư", "/admin/job-review-queue", "/admin/job-review-detail"),
    OFFERING("Khóa học", "/admin/manage?tab=offerings", "/admin/offering-review-detail"),
    TUTOR_PROFILE("Hồ sơ gia sư", "/admin/tutor-review-queue", "/admin/tutor-review-detail");

    private final String label;
    private final String queuePath;
    private final String detailBasePath;

    ModerationTargetType(String label, String queuePath, String detailBasePath) {
        this.label = label;
        this.queuePath = queuePath;
        this.detailBasePath = detailBasePath;
    }

    public String label() {
        return label;
    }

    public String queuePath() {
        return queuePath;
    }

    public String detailPath(Long id) {
        return detailBasePath + "?id=" + id;
    }
}
