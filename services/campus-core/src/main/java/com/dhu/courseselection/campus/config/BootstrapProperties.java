package com.dhu.courseselection.campus.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.bootstrap")
public record BootstrapProperties(
        boolean enabled,
        String adminUsername,
        String adminPassword,
        String adminDisplayName,
        String studentUsername,
        String studentPassword,
        String studentDisplayName
) {
}
