package com.dhu.courseselection.campus.identity;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.Set;

public final class AdminIdentityDtos {

    private AdminIdentityDtos() {
    }

    public record RoleView(
            String code,
            String name,
            List<String> permissions
    ) {
    }

    public record UserView(
            long id,
            String username,
            String displayName,
            boolean enabled,
            List<RoleView> roles
    ) {
    }

    public record CreateUserRequest(
            @NotBlank
            @Pattern(regexp = "[A-Za-z0-9._-]{3,64}")
            String username,
            @NotBlank @Size(max = 100) String displayName,
            @NotBlank @Size(min = 12, max = 128) String password,
            boolean enabled,
            @NotEmpty @Size(max = 10) Set<@NotBlank @Size(max = 64) String> roleCodes
    ) {
    }

    public record UpdateUserRequest(
            @NotBlank @Size(max = 100) String displayName,
            boolean enabled,
            @NotEmpty @Size(max = 10) Set<@NotBlank @Size(max = 64) String> roleCodes
    ) {
    }

    public record ResetPasswordRequest(
            @NotBlank @Size(min = 12, max = 128) String password
    ) {
    }
}
