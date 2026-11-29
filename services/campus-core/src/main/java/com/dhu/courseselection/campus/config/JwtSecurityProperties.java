package com.dhu.courseselection.campus.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "app.security.jwt")
public record JwtSecurityProperties(
        String secret,
        String issuer,
        Duration accessTokenTtl
) {
}
