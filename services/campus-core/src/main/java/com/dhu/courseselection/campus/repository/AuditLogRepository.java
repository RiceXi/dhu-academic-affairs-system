package com.dhu.courseselection.campus.repository;

import com.dhu.courseselection.campus.domain.AuditLogEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AuditLogRepository extends JpaRepository<AuditLogEntity, Long> {

    List<AuditLogEntity> findTop100ByOrderByCreatedAtDesc();
}
