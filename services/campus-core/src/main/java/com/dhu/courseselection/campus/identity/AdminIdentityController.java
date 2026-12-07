package com.dhu.courseselection.campus.identity;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.web.TraceIdFilter;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;

@RestController
@RequestMapping("/api/v1/admin/identity")
public class AdminIdentityController {

    private final AdminIdentityService identityService;

    public AdminIdentityController(AdminIdentityService identityService) {
        this.identityService = identityService;
    }

    @GetMapping("/users")
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('identity:read')")
    public ApiResponse<List<AdminIdentityDtos.UserView>> users() {
        return success(identityService.listUsers());
    }

    @GetMapping("/users/{userId}")
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('identity:read')")
    public ApiResponse<AdminIdentityDtos.UserView> user(@PathVariable long userId) {
        return success(identityService.getUser(positive(userId)));
    }

    @GetMapping("/roles")
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('identity:read')")
    public ApiResponse<List<AdminIdentityDtos.RoleView>> roles() {
        return success(identityService.listRoles());
    }

    @PostMapping("/users")
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('identity:write')")
    public ResponseEntity<ApiResponse<AdminIdentityDtos.UserView>> createUser(
            Authentication authentication,
            @Valid @RequestBody AdminIdentityDtos.CreateUserRequest request
    ) {
        AdminIdentityDtos.UserView created = identityService.createUser(authentication.getName(), request);
        return ResponseEntity.created(URI.create("/api/v1/admin/identity/users/" + created.id()))
                .body(success(created));
    }

    @PatchMapping("/users/{userId}")
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('identity:write')")
    public ApiResponse<AdminIdentityDtos.UserView> updateUser(
            Authentication authentication,
            @PathVariable long userId,
            @Valid @RequestBody AdminIdentityDtos.UpdateUserRequest request
    ) {
        return success(identityService.updateUser(authentication.getName(), positive(userId), request));
    }

    @PutMapping("/users/{userId}/password")
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('identity:write')")
    public ApiResponse<Void> resetPassword(
            Authentication authentication,
            @PathVariable long userId,
            @Valid @RequestBody AdminIdentityDtos.ResetPasswordRequest request
    ) {
        identityService.resetPassword(authentication.getName(), positive(userId), request);
        return success(null);
    }

    private static long positive(long value) {
        if (value <= 0) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR);
        }
        return value;
    }

    private static <T> ApiResponse<T> success(T data) {
        return ApiResponse.success(data, TraceIdFilter.currentTraceId());
    }
}
