package com.dhu.courseselection.campus.identity;

import com.dhu.courseselection.campus.domain.RoleEntity;
import com.dhu.courseselection.campus.domain.UserAccount;
import com.dhu.courseselection.campus.repository.UserAccountRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class IdentityDirectory {
    private final UserAccountRepository users;

    public IdentityDirectory(UserAccountRepository users) {
        this.users = users;
    }

    @Transactional(readOnly = true)
    public Optional<Account> activeAccount(String username) {
        return users.findByUsername(username).filter(UserAccount::isEnabled).map(this::account);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Account> lockActiveAccount(String username) {
        return users.lockByUsername(username).filter(UserAccount::isEnabled).map(this::account);
    }

    private Account account(UserAccount user) {
        return new Account(user.getId(), user.getRoles().stream().map(RoleEntity::getCode)
                .collect(Collectors.toUnmodifiableSet()));
    }

    public record Account(long id, Set<String> roles) {
    }
}
