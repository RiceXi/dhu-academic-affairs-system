package com.dhu.courseselection.campus.auth;

import com.dhu.courseselection.campus.config.RefreshTokenProperties;
import com.dhu.courseselection.campus.repository.RefreshTokenRepository;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Component
public class RefreshTokenCleanupJob {

    private final RefreshTokenRepository repository;
    private final RefreshTokenProperties properties;

    public RefreshTokenCleanupJob(
            RefreshTokenRepository repository,
            RefreshTokenProperties properties
    ) {
        if (properties.retention() == null
                || properties.retention().isZero()
                || properties.retention().isNegative()) {
            throw new IllegalStateException("REFRESH_TOKEN_CLEANUP_RETENTION must be positive");
        }
        this.repository = repository;
        this.properties = properties;
    }

    @Scheduled(cron = "${app.security.refresh-token.cleanup-cron:0 0 3 * * *}")
    @Transactional
    public void cleanup() {
        Instant cutoff = Instant.now().minus(properties.retention());
        repository.deleteByExpiresAtBefore(cutoff);
        repository.deleteByRevokedAtBefore(cutoff);
    }
}
