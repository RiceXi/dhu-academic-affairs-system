package com.dhu.courseselection.campus.auth;

import com.dhu.courseselection.campus.audit.AuditLogService;
import com.dhu.courseselection.campus.domain.UserAccount;
import com.dhu.courseselection.campus.repository.UserAccountRepository;
import com.dhu.courseselection.campus.security.AuthRateLimiter;
import com.dhu.courseselection.campus.security.ClientIpResolver;
import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthenticationManager authenticationManager;
    private final AuthTokenService tokenService;
    private final UserAccountRepository userRepository;
    private final AuditLogService auditLogService;
    private final AuthRateLimiter rateLimiter;
    private final ClientIpResolver clientIpResolver;

    public AuthController(
            AuthenticationManager authenticationManager,
            AuthTokenService tokenService,
            UserAccountRepository userRepository,
            AuditLogService auditLogService,
            AuthRateLimiter rateLimiter,
            ClientIpResolver clientIpResolver
    ) {
        this.authenticationManager = authenticationManager;
        this.tokenService = tokenService;
        this.userRepository = userRepository;
        this.auditLogService = auditLogService;
        this.rateLimiter = rateLimiter;
        this.clientIpResolver = clientIpResolver;
    }

    @PostMapping("/login")
    public ApiResponse<AuthDtos.LoginResponse> login(
            @Valid @RequestBody AuthDtos.LoginRequest request,
            HttpServletRequest servletRequest
    ) {
        String clientAddress = clientIpResolver.resolve(servletRequest);
        if (!rateLimiter.tryAcquire(AuthRateLimiter.LOGIN_SCOPE, clientAddress)) {
            throw new BusinessException(ErrorCode.RATE_LIMITED);
        }
        try {
            Authentication authentication = authenticationManager.authenticate(
                    UsernamePasswordAuthenticationToken.unauthenticated(
                            request.username().trim(),
                            request.password()
                    )
            );
            UserAccount account = userRepository.findByUsername(request.username().trim())
                    .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_CREDENTIALS));
            AuthTokenService.TokenBundle tokens = tokenService.issue(
                    account.getUsername(),
                    authentication.getAuthorities()
            );

            auditLogService.record(
                    "AUTH_LOGIN",
                    account.getUsername(),
                    "SUCCESS",
                    "/api/v1/auth/login",
                    "remoteAddress=" + clientAddress
            );

            return ApiResponse.success(
                    toLoginResponse(tokens),
                    TraceIdFilter.currentTraceId()
            );
        } catch (AuthenticationException exception) {
            auditLogService.record(
                    "AUTH_LOGIN",
                    request.username(),
                    "FAILED",
                    "/api/v1/auth/login",
                    "remoteAddress=" + clientAddress
            );
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
        }
    }

    @GetMapping("/me")
    @SecurityRequirement(name = "bearerAuth")
    public ApiResponse<AuthDtos.CurrentUserResponse> me(Authentication authentication) {
        String displayName = authentication.getName();
        if (authentication instanceof JwtAuthenticationToken jwtAuthentication) {
            Jwt jwt = jwtAuthentication.getToken();
            displayName = jwt.getClaimAsString("displayName");
        }
        List<String> authorities = authentication.getAuthorities().stream()
                .map(authority -> authority.getAuthority())
                .sorted()
                .toList();
        return ApiResponse.success(
                new AuthDtos.CurrentUserResponse(authentication.getName(), displayName, authorities),
                TraceIdFilter.currentTraceId()
        );
    }

    @PostMapping("/refresh")
    public ApiResponse<AuthDtos.LoginResponse> refresh(
            @Valid @RequestBody AuthDtos.RefreshTokenRequest request,
            HttpServletRequest servletRequest
    ) {
        String clientAddress = clientIpResolver.resolve(servletRequest);
        if (!rateLimiter.tryAcquire(AuthRateLimiter.REFRESH_SCOPE, clientAddress)) {
            throw new BusinessException(ErrorCode.RATE_LIMITED);
        }
        try {
            AuthTokenService.TokenBundle tokens = tokenService.rotate(request.refreshToken());
            auditLogService.record(
                    "AUTH_REFRESH",
                    tokens.username(),
                    "SUCCESS",
                    "/api/v1/auth/refresh",
                    "remoteAddress=" + clientAddress
            );
            return ApiResponse.success(toLoginResponse(tokens), TraceIdFilter.currentTraceId());
        } catch (BusinessException exception) {
            auditLogService.record(
                    "AUTH_REFRESH",
                    "unknown",
                    "FAILED",
                    "/api/v1/auth/refresh",
                    "remoteAddress=" + clientAddress
            );
            throw exception;
        }
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout(
            @Valid @RequestBody AuthDtos.LogoutRequest request,
            HttpServletRequest servletRequest
    ) {
        String actor = tokenService.revoke(request.refreshToken()).orElse("unknown");
        String clientAddress = clientIpResolver.resolve(servletRequest);
        auditLogService.record(
                "AUTH_LOGOUT",
                actor,
                "SUCCESS",
                "/api/v1/auth/logout",
                "remoteAddress=" + clientAddress
        );
        return ApiResponse.success(null, TraceIdFilter.currentTraceId());
    }

    private AuthDtos.LoginResponse toLoginResponse(AuthTokenService.TokenBundle tokens) {
        long accessExpiresIn = Math.max(
                0,
                Duration.between(Instant.now(), tokens.accessExpiresAt()).toSeconds()
        );
        long refreshExpiresIn = Math.max(
                0,
                Duration.between(Instant.now(), tokens.refreshExpiresAt()).toSeconds()
        );
        AuthDtos.UserSummary user = new AuthDtos.UserSummary(
                tokens.username(),
                tokens.displayName(),
                tokens.authorities()
        );
        return new AuthDtos.LoginResponse(
                tokens.accessToken(),
                tokens.refreshToken(),
                "Bearer",
                accessExpiresIn,
                refreshExpiresIn,
                user
        );
    }
}
