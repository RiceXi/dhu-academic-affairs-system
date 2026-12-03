package com.dhu.courseselection.campus.auth;

import com.dhu.courseselection.campus.config.RefreshTokenProperties;
import com.dhu.courseselection.campus.repository.RefreshTokenRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class RefreshTokenCleanupJobTest {

    @Mock
    private RefreshTokenRepository repository;

    @Test
    void deletesExpiredAndOldRevokedTokens() {
        Instant now = Instant.parse("2026-12-03T00:00:00Z");
        RefreshTokenCleanupJob job = new RefreshTokenCleanupJob(
                repository,
                new RefreshTokenProperties(
                        Duration.ofDays(7),
                        Duration.ofDays(30),
                        "0 0 3 * * *"
                ),
                Clock.fixed(now, ZoneOffset.UTC)
        );

        job.cleanup();

        verify(repository).deleteByExpiresAtBefore(now);
        verify(repository).deleteByRevokedAtBefore(now.minus(Duration.ofDays(30)));
    }
}
