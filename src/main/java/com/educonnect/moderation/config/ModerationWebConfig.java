package com.educonnect.moderation.config;

import com.educonnect.moderation.service.ModerationService;
import com.educonnect.moderation.web.ModerationViewInterceptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Đăng ký interceptor gắn kết quả phân tích AI vào các trang kiểm duyệt quản trị. */
@Configuration
@Profile("db-dev")
public class ModerationWebConfig implements WebMvcConfigurer {
    private final ObjectProvider<ModerationService> moderationServiceProvider;

    public ModerationWebConfig(ObjectProvider<ModerationService> moderationServiceProvider) {
        this.moderationServiceProvider = moderationServiceProvider;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        ModerationService service = moderationServiceProvider.getIfAvailable();
        if (service == null) return;
        registry.addInterceptor(new ModerationViewInterceptor(service)).addPathPatterns(
                "/admin/job-review-queue",
                "/admin/job-review-detail",
                "/admin/tutor-review-queue",
                "/admin/tutor-review-detail",
                "/admin/manage",
                "/admin/offering-review-detail");
    }
}
