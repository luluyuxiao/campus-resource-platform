package com.john.campus.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.full-text.enabled", havingValue = "true")
class SearchIndexSchedulingConfig {
    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler fullTextScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("full-text-index-relay-");
        scheduler.setAwaitTerminationSeconds(10);
        return scheduler;
    }
}
