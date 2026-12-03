package com.dhu.courseselection.campus.security;

import com.dhu.courseselection.campus.config.AuthRateLimitProperties;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;

@Component
public class AuthRateLimiter {

    public static final String LOGIN_SCOPE = "login";
    public static final String REFRESH_SCOPE = "refresh";

    private final AuthRateLimitProperties properties;
    private final Cache<String, AtomicInteger> counters;

    public AuthRateLimiter(AuthRateLimitProperties properties) {
        if (properties.window() == null || properties.window().isZero() || properties.window().isNegative()) {
            throw new IllegalStateException("AUTH_RATE_LIMIT_WINDOW must be positive");
        }
        if (properties.loginMaxAttempts() <= 0 || properties.refreshMaxAttempts() <= 0) {
            throw new IllegalStateException("Authentication rate limits must be positive");
        }
        this.properties = properties;
        this.counters = Caffeine.newBuilder()
                .expireAfterWrite(properties.window())
                .maximumSize(100_000)
                .build();
    }

    public boolean tryAcquire(String scope, String clientKey) {
        String normalizedClient = clientKey == null || clientKey.isBlank() ? "unknown" : clientKey;
        int limit = LOGIN_SCOPE.equals(scope)
                ? properties.loginMaxAttempts()
                : properties.refreshMaxAttempts();
        AtomicInteger counter = counters.get(
                scope + ":" + normalizedClient,
                ignored -> new AtomicInteger()
        );
        return counter.incrementAndGet() <= limit;
    }
}
