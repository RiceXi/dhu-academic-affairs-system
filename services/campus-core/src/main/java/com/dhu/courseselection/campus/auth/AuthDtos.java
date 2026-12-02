package com.dhu.courseselection.campus.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

public final class AuthDtos {

    private AuthDtos() {
    }

    public record LoginRequest(
            @NotBlank @Size(max = 64) String username,
            @NotBlank @Size(max = 128) String password
    ) {
    }

    public record UserSummary(
            String username,
            String displayName,
            List<String> authorities
    ) {
    }

    public record LoginResponse(
            String accessToken,
            String refreshToken,
            String tokenType,
            long expiresInSeconds,
            long refreshExpiresInSeconds,
            UserSummary user
    ) {
    }

    public record RefreshTokenRequest(
            @NotBlank @Size(max = 256) String refreshToken
    ) {
    }

    public record LogoutRequest(
            @NotBlank @Size(max = 256) String refreshToken
    ) {
    }

    public record CurrentUserResponse(
            String username,
            String displayName,
            List<String> authorities
    ) {
    }
}
