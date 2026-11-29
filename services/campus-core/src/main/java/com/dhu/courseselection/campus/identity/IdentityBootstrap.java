package com.dhu.courseselection.campus.identity;

import com.dhu.courseselection.campus.config.BootstrapProperties;
import com.dhu.courseselection.campus.domain.RoleEntity;
import com.dhu.courseselection.campus.domain.UserAccount;
import com.dhu.courseselection.campus.repository.RoleRepository;
import com.dhu.courseselection.campus.repository.UserAccountRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class IdentityBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(IdentityBootstrap.class);

    private final BootstrapProperties properties;
    private final UserAccountRepository userRepository;
    private final RoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;

    public IdentityBootstrap(
            BootstrapProperties properties,
            UserAccountRepository userRepository,
            RoleRepository roleRepository,
            PasswordEncoder passwordEncoder
    ) {
        this.properties = properties;
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (!properties.enabled()) {
            return;
        }
        requirePassword(properties.adminPassword(), "BOOTSTRAP_ADMIN_PASSWORD");
        requirePassword(properties.studentPassword(), "BOOTSTRAP_STUDENT_PASSWORD");

        createUserIfMissing(
                properties.adminUsername(),
                properties.adminPassword(),
                properties.adminDisplayName(),
                "ADMIN"
        );
        createUserIfMissing(
                properties.studentUsername(),
                properties.studentPassword(),
                properties.studentDisplayName(),
                "STUDENT"
        );
    }

    private void createUserIfMissing(String username, String password, String displayName, String roleCode) {
        if (username == null || username.isBlank() || userRepository.findByUsername(username).isPresent()) {
            return;
        }
        RoleEntity role = roleRepository.findByCode(roleCode)
                .orElseThrow(() -> new IllegalStateException("Role not found: " + roleCode));
        UserAccount account = new UserAccount(
                username.trim(),
                passwordEncoder.encode(password),
                displayName == null || displayName.isBlank() ? username : displayName,
                true
        );
        account.addRole(role);
        userRepository.save(account);
        log.info("Created bootstrap user '{}' with role {}", username, roleCode);
    }

    private void requirePassword(String password, String propertyName) {
        if (password == null || password.isBlank()) {
            throw new IllegalStateException(propertyName + " must be configured when bootstrap is enabled");
        }
    }
}
