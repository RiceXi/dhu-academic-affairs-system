package com.dhu.courseselection.campus.security;

import com.dhu.courseselection.campus.config.AuthRateLimitProperties;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class AuthRateLimiterTest {

    @Test
    void enforcesIndependentLoginAndRefreshLimits() {
        AuthRateLimiter limiter = new AuthRateLimiter(
                new AuthRateLimitProperties(2, 3, Duration.ofMinutes(1))
        );

        assertThat(limiter.tryAcquire(AuthRateLimiter.LOGIN_SCOPE, "127.0.0.1")).isTrue();
        assertThat(limiter.tryAcquire(AuthRateLimiter.LOGIN_SCOPE, "127.0.0.1")).isTrue();
        assertThat(limiter.tryAcquire(AuthRateLimiter.LOGIN_SCOPE, "127.0.0.1")).isFalse();

        assertThat(limiter.tryAcquire(AuthRateLimiter.REFRESH_SCOPE, "127.0.0.1")).isTrue();
        assertThat(limiter.tryAcquire(AuthRateLimiter.REFRESH_SCOPE, "127.0.0.1")).isTrue();
        assertThat(limiter.tryAcquire(AuthRateLimiter.REFRESH_SCOPE, "127.0.0.1")).isTrue();
        assertThat(limiter.tryAcquire(AuthRateLimiter.REFRESH_SCOPE, "127.0.0.1")).isFalse();
    }

    @Test
    void tracksDifferentClientsSeparately() {
        AuthRateLimiter limiter = new AuthRateLimiter(
                new AuthRateLimitProperties(1, 1, Duration.ofMinutes(1))
        );

        assertThat(limiter.tryAcquire(AuthRateLimiter.LOGIN_SCOPE, "client-a")).isTrue();
        assertThat(limiter.tryAcquire(AuthRateLimiter.LOGIN_SCOPE, "client-a")).isFalse();
        assertThat(limiter.tryAcquire(AuthRateLimiter.LOGIN_SCOPE, "client-b")).isTrue();
    }
}
