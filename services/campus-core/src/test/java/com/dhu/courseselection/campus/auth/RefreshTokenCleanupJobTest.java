package com.dhu.courseselection.campus.auth;

import com.dhu.courseselection.campus.config.RefreshTokenProperties;
import com.dhu.courseselection.campus.repository.RefreshTokenRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class RefreshTokenCleanupJobTest {

    @Mock
    private RefreshTokenRepository repository;

    @Test
    void deletesExpiredAndOldRevokedTokens() {
        RefreshTokenCleanupJob job = new RefreshTokenCleanupJob(
                repository,
                new RefreshTokenProperties(
                        Duration.ofDays(7),
                        Duration.ofDays(30),
                        "0 0 3 * * *"
                )
        );

        job.cleanup();

        verify(repository).deleteByExpiresAtBefore(any(Instant.class));
        verify(repository).deleteByRevokedAtBefore(any(Instant.class));
    }
}
