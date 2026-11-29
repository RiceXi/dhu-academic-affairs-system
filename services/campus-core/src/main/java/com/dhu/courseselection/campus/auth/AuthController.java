package com.dhu.courseselection.campus.auth;

import com.dhu.courseselection.campus.audit.AuditLogService;
import com.dhu.courseselection.campus.domain.UserAccount;
import com.dhu.courseselection.campus.repository.UserAccountRepository;
import com.dhu.courseselection.campus.security.JwtTokenService;
import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.web.TraceIdFilter;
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
    private final JwtTokenService tokenService;
    private final UserAccountRepository userRepository;
    private final AuditLogService auditLogService;

    public AuthController(
            AuthenticationManager authenticationManager,
            JwtTokenService tokenService,
            UserAccountRepository userRepository,
            AuditLogService auditLogService
    ) {
        this.authenticationManager = authenticationManager;
        this.tokenService = tokenService;
        this.userRepository = userRepository;
        this.auditLogService = auditLogService;
    }

    @PostMapping("/login")
    public ApiResponse<AuthDtos.LoginResponse> login(
            @Valid @RequestBody AuthDtos.LoginRequest request,
            HttpServletRequest servletRequest
    ) {
        try {
            Authentication authentication = authenticationManager.authenticate(
                    UsernamePasswordAuthenticationToken.unauthenticated(
                            request.username().trim(),
                            request.password()
                    )
            );
            UserAccount account = userRepository.findByUsername(request.username().trim())
                    .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_CREDENTIALS));
            JwtTokenService.IssuedToken issuedToken = tokenService.issue(
                    account.getUsername(),
                    account.getDisplayName(),
                    authentication.getAuthorities()
            );

            auditLogService.record(
                    "AUTH_LOGIN",
                    account.getUsername(),
                    "SUCCESS",
                    "/api/v1/auth/login",
                    "remoteAddress=" + servletRequest.getRemoteAddr()
            );

            long expiresIn = Math.max(
                    0,
                    Duration.between(Instant.now(), issuedToken.expiresAt()).toSeconds()
            );
            AuthDtos.UserSummary user = toUserSummary(
                    account.getUsername(),
                    account.getDisplayName(),
                    authentication
            );
            return ApiResponse.success(
                    new AuthDtos.LoginResponse(issuedToken.value(), "Bearer", expiresIn, user),
                    TraceIdFilter.currentTraceId()
            );
        } catch (AuthenticationException exception) {
            auditLogService.record(
                    "AUTH_LOGIN",
                    request.username(),
                    "FAILED",
                    "/api/v1/auth/login",
                    "remoteAddress=" + servletRequest.getRemoteAddr()
            );
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
        }
    }

    @GetMapping("/me")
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

    private AuthDtos.UserSummary toUserSummary(
            String username,
            String displayName,
            Authentication authentication
    ) {
        List<String> authorities = authentication.getAuthorities().stream()
                .map(authority -> authority.getAuthority())
                .sorted()
                .toList();
        return new AuthDtos.UserSummary(username, displayName, authorities);
    }
}
