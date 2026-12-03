package com.dhu.courseselection.campus.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "app.security.rate-limit")
public record AuthRateLimitProperties(
        int loginMaxAttempts,
        int refreshMaxAttempts,
        Duration window
) {
}
