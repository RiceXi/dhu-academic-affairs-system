package com.dhu.courseselection.campus.auth;

import com.dhu.courseselection.campus.config.RefreshTokenProperties;
import com.dhu.courseselection.campus.domain.RefreshTokenEntity;
import com.dhu.courseselection.campus.domain.UserAccount;
import com.dhu.courseselection.campus.repository.RefreshTokenRepository;
import com.dhu.courseselection.campus.repository.UserAccountRepository;
import com.dhu.courseselection.campus.security.AppUserDetailsService;
import com.dhu.courseselection.campus.security.JwtTokenService;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

@Service
public class AuthTokenService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final JwtTokenService jwtTokenService;
    private final RefreshTokenRepository refreshTokenRepository;
    private final UserAccountRepository userAccountRepository;
    private final AppUserDetailsService userDetailsService;
    private final RefreshTokenProperties refreshTokenProperties;

    public AuthTokenService(
            JwtTokenService jwtTokenService,
            RefreshTokenRepository refreshTokenRepository,
            UserAccountRepository userAccountRepository,
            AppUserDetailsService userDetailsService,
            RefreshTokenProperties refreshTokenProperties
    ) {
        if (refreshTokenProperties.ttl() == null
                || refreshTokenProperties.ttl().isZero()
                || refreshTokenProperties.ttl().isNegative()) {
            throw new IllegalStateException("REFRESH_TOKEN_TTL must be positive");
        }
        this.jwtTokenService = jwtTokenService;
        this.refreshTokenRepository = refreshTokenRepository;
        this.userAccountRepository = userAccountRepository;
        this.userDetailsService = userDetailsService;
        this.refreshTokenProperties = refreshTokenProperties;
    }

    @Transactional
    public TokenBundle issue(
            String username,
            Collection<? extends GrantedAuthority> authorities
    ) {
        UserAccount account = userAccountRepository.findByUsername(username)
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
        return issueTokens(account, authorities);
    }

    @Transactional
    public TokenBundle rotate(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw invalidRefreshToken();
        }
        String currentHash = hash(rawRefreshToken.trim());
        RefreshTokenEntity currentToken = refreshTokenRepository.findByTokenHashForUpdate(currentHash)
                .orElseThrow(this::invalidRefreshToken);

        Instant now = Instant.now();
        if (currentToken.getRevokedAt() != null || !currentToken.getExpiresAt().isAfter(now)) {
            throw invalidRefreshToken();
        }

        UserAccount account = currentToken.getUser();
        if (!account.isEnabled()) {
            throw invalidRefreshToken();
        }
        UserDetails userDetails = userDetailsService.loadUserByUsername(account.getUsername());

        String newRawToken = generateRawToken();
        String newHash = hash(newRawToken);
        Instant newExpiry = now.plus(refreshTokenProperties.ttl());
        currentToken.revoke(newHash, now);
        refreshTokenRepository.save(new RefreshTokenEntity(account, newHash, newExpiry));

        JwtTokenService.IssuedToken accessToken = jwtTokenService.issue(
                account.getUsername(),
                account.getDisplayName(),
                userDetails.getAuthorities()
        );
        return toBundle(account, userDetails.getAuthorities(), accessToken, newRawToken, newExpiry);
    }

    @Transactional
    public Optional<String> revoke(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return Optional.empty();
        }
        return refreshTokenRepository.findByTokenHashForUpdate(hash(rawRefreshToken.trim()))
                .map(token -> {
                    if (token.getRevokedAt() == null) {
                        token.revoke(null, Instant.now());
                    }
                    return token.getUser().getUsername();
                });
    }

    private TokenBundle issueTokens(
            UserAccount account,
            Collection<? extends GrantedAuthority> authorities
    ) {
        String rawRefreshToken = generateRawToken();
        String refreshHash = hash(rawRefreshToken);
        Instant refreshExpiresAt = Instant.now().plus(refreshTokenProperties.ttl());
        refreshTokenRepository.save(new RefreshTokenEntity(account, refreshHash, refreshExpiresAt));

        JwtTokenService.IssuedToken accessToken = jwtTokenService.issue(
                account.getUsername(),
                account.getDisplayName(),
                authorities
        );
        return toBundle(account, authorities, accessToken, rawRefreshToken, refreshExpiresAt);
    }

    private TokenBundle toBundle(
            UserAccount account,
            Collection<? extends GrantedAuthority> authorities,
            JwtTokenService.IssuedToken accessToken,
            String refreshToken,
            Instant refreshExpiresAt
    ) {
        List<String> authorityNames = authorities.stream()
                .map(GrantedAuthority::getAuthority)
                .sorted()
                .toList();
        return new TokenBundle(
                accessToken.value(),
                accessToken.expiresAt(),
                refreshToken,
                refreshExpiresAt,
                account.getUsername(),
                account.getDisplayName(),
                authorityNames
        );
    }

    private String generateRawToken() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String hash(String rawToken) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    private BusinessException invalidRefreshToken() {
        return new BusinessException(ErrorCode.INVALID_REFRESH_TOKEN);
    }

    public record TokenBundle(
            String accessToken,
            Instant accessExpiresAt,
            String refreshToken,
            Instant refreshExpiresAt,
            String username,
            String displayName,
            List<String> authorities
    ) {
    }
}
