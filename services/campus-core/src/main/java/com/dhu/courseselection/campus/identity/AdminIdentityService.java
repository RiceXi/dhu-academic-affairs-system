package com.dhu.courseselection.campus.identity;

import com.dhu.courseselection.campus.audit.AuditLogService;
import com.dhu.courseselection.campus.domain.RoleEntity;
import com.dhu.courseselection.campus.domain.UserAccount;
import com.dhu.courseselection.campus.repository.RefreshTokenRepository;
import com.dhu.courseselection.campus.repository.RoleRepository;
import com.dhu.courseselection.campus.repository.UserAccountRepository;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

@Service
@Transactional(readOnly = true)
public class AdminIdentityService {

    private static final int BCRYPT_MAX_PASSWORD_BYTES = 72;

    private final UserAccountRepository users;
    private final RoleRepository roles;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordEncoder passwordEncoder;
    private final AuditLogService auditLog;

    public AdminIdentityService(
            UserAccountRepository users,
            RoleRepository roles,
            RefreshTokenRepository refreshTokens,
            PasswordEncoder passwordEncoder,
            AuditLogService auditLog
    ) {
        this.users = users;
        this.roles = roles;
        this.refreshTokens = refreshTokens;
        this.passwordEncoder = passwordEncoder;
        this.auditLog = auditLog;
    }

    public List<AdminIdentityDtos.UserView> listUsers() {
        return users.findAllWithRoles().stream().map(this::toView).toList();
    }

    public AdminIdentityDtos.UserView getUser(long userId) {
        return toView(requireUser(userId));
    }

    public List<AdminIdentityDtos.RoleView> listRoles() {
        return roles.findAllWithPermissions().stream().map(this::toRoleView).toList();
    }

    @Transactional
    public AdminIdentityDtos.UserView createUser(String actor, AdminIdentityDtos.CreateUserRequest request) {
        String username = request.username();
        if (users.existsByUsername(username)) {
            throw new BusinessException(ErrorCode.IDENTITY_USERNAME_CONFLICT);
        }
        Set<RoleEntity> assignedRoles = resolveRoles(request.roleCodes());
        UserAccount user = new UserAccount(
                username,
                encodePassword(request.password()),
                request.displayName().trim(),
                request.enabled()
        );
        user.replaceRoles(assignedRoles);
        try {
            users.saveAndFlush(user);
        } catch (DataIntegrityViolationException conflict) {
            throw new BusinessException(ErrorCode.IDENTITY_USERNAME_CONFLICT);
        }
        audit(actor, "IDENTITY_USER_CREATE", user, "created");
        return toView(user);
    }

    @Transactional
    public AdminIdentityDtos.UserView updateUser(
            String actor,
            long userId,
            AdminIdentityDtos.UpdateUserRequest request
    ) {
        UserAccount user = requireUserForUpdate(userId);
        Set<String> currentRoleCodes = roleCodes(user);
        Set<String> nextRoleCodes = normalizeRoleCodes(request.roleCodes());
        boolean losesAdmin = currentRoleCodes.contains("ADMIN")
                && (!request.enabled() || !nextRoleCodes.contains("ADMIN"));
        if (user.isEnabled() && losesAdmin) {
            ensureAnotherEnabledAdmin(userId);
        }

        boolean rolesChanged = !currentRoleCodes.equals(nextRoleCodes);
        boolean disabling = user.isEnabled() && !request.enabled();
        user.updateProfile(request.displayName().trim(), request.enabled());
        user.replaceRoles(resolveRoles(nextRoleCodes));
        users.saveAndFlush(user);
        if (rolesChanged || disabling) {
            refreshTokens.revokeActiveByUserId(userId, Instant.now());
        }
        audit(actor, "IDENTITY_USER_UPDATE", user, "updated");
        return toView(user);
    }

    @Transactional
    public void resetPassword(String actor, long userId, AdminIdentityDtos.ResetPasswordRequest request) {
        UserAccount user = requireUserForUpdate(userId);
        user.updatePasswordHash(encodePassword(request.password()));
        users.saveAndFlush(user);
        refreshTokens.revokeActiveByUserId(userId, Instant.now());
        audit(actor, "IDENTITY_PASSWORD_RESET", user, "refreshTokensRevoked=true");
    }

    private void ensureAnotherEnabledAdmin(long userId) {
        List<UserAccount> enabledAdmins = users.lockEnabledAdmins();
        boolean anotherAdmin = enabledAdmins.stream().anyMatch(admin -> !admin.getId().equals(userId));
        if (!anotherAdmin) {
            throw new BusinessException(ErrorCode.IDENTITY_LAST_ADMIN);
        }
    }

    private UserAccount requireUser(long userId) {
        return users.findByIdWithRoles(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    }

    private UserAccount requireUserForUpdate(long userId) {
        users.lockById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        return users.findByIdWithRoles(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    }

    private String encodePassword(String password) {
        if (password.getBytes(StandardCharsets.UTF_8).length > BCRYPT_MAX_PASSWORD_BYTES) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR);
        }
        return passwordEncoder.encode(password);
    }

    private Set<RoleEntity> resolveRoles(Set<String> requestedCodes) {
        Set<String> codes = normalizeRoleCodes(requestedCodes);
        List<RoleEntity> resolved = roles.findAllByCodeInWithPermissions(codes);
        if (resolved.size() != codes.size()) {
            throw new BusinessException(ErrorCode.IDENTITY_ROLE_INVALID);
        }
        return resolved.stream()
                .sorted(Comparator.comparing(RoleEntity::getCode))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private Set<String> normalizeRoleCodes(Set<String> roleCodes) {
        return roleCodes.stream()
                .map(code -> code.trim().toUpperCase(Locale.ROOT))
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private Set<String> roleCodes(UserAccount user) {
        return user.getRoles().stream()
                .map(RoleEntity::getCode)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private AdminIdentityDtos.UserView toView(UserAccount user) {
        List<AdminIdentityDtos.RoleView> assignedRoles = user.getRoles().stream()
                .sorted(Comparator.comparing(RoleEntity::getCode))
                .map(this::toRoleView)
                .toList();
        return new AdminIdentityDtos.UserView(
                user.getId(),
                user.getUsername(),
                user.getDisplayName(),
                user.isEnabled(),
                assignedRoles
        );
    }

    private AdminIdentityDtos.RoleView toRoleView(RoleEntity role) {
        List<String> permissions = role.getPermissions().stream()
                .map(permission -> permission.getCode())
                .sorted()
                .toList();
        return new AdminIdentityDtos.RoleView(role.getCode(), role.getName(), permissions);
    }

    private void audit(String actor, String action, UserAccount user, String suffix) {
        String details = "roles=" + roleCodes(user) + ",enabled=" + user.isEnabled() + "," + suffix;
        auditLog.record(action, actor, "SUCCESS", "user:" + user.getId(), details);
    }
}
