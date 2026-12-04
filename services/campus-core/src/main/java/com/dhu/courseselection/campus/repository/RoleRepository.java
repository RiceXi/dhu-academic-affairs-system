package com.dhu.courseselection.campus.repository;

import com.dhu.courseselection.campus.domain.RoleEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface RoleRepository extends JpaRepository<RoleEntity, Long> {

    Optional<RoleEntity> findByCode(String code);

    @Query("select distinct role from RoleEntity role left join fetch role.permissions order by role.code")
    List<RoleEntity> findAllWithPermissions();

    @Query("""
            select distinct role
            from RoleEntity role
            left join fetch role.permissions
            where role.code in :codes
            """)
    List<RoleEntity> findAllByCodeInWithPermissions(@Param("codes") Collection<String> codes);
}
