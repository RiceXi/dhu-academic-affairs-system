package com.dhu.courseselection.campus.repository;

import com.dhu.courseselection.campus.domain.UserAccount;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface UserAccountRepository extends JpaRepository<UserAccount, Long> {

    Optional<UserAccount> findByUsername(String username);

    boolean existsByUsername(String username);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from UserAccount u where u.username = :username")
    Optional<UserAccount> lockByUsername(@Param("username") String username);

    List<UserAccount> findAllByOrderByUsernameAsc();

    @EntityGraph(attributePaths = {"roles", "roles.permissions"})
    @Query("select distinct user from UserAccount user order by user.username")
    List<UserAccount> findAllWithRoles();

    @EntityGraph(attributePaths = {"roles", "roles.permissions"})
    @Query("select distinct user from UserAccount user where user.id = :userId")
    Optional<UserAccount> findByIdWithRoles(@Param("userId") long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select user.id from UserAccount user where user.id = :userId")
    Optional<Long> lockById(@Param("userId") long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select distinct user
            from UserAccount user
            join user.roles role
            where user.enabled = true and role.code = 'ADMIN'
            order by user.id
            """)
    List<UserAccount> lockEnabledAdmins();
}
