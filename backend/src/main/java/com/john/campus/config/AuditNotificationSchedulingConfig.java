package com.john.campus.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
class AuditNotificationSchedulingConfig {
    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler auditNotificationScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("audit-notification-");
        scheduler.setAwaitTerminationSeconds(10);
        return scheduler;
    }
}
