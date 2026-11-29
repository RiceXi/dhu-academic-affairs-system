package com.dhu.courseselection.campus.audit;

import com.dhu.courseselection.campus.repository.AuditLogRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class AuditQueryService {

    private final AuditLogRepository repository;

    public AuditQueryService(AuditLogRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public List<AuditLogView> latest() {
        return repository.findTop100ByOrderByCreatedAtDesc().stream()
                .map(log -> new AuditLogView(
                        log.getId(),
                        log.getAction(),
                        log.getActor(),
                        log.getOutcome(),
                        log.getResource(),
                        log.getTraceId(),
                        log.getDetails(),
                        log.getCreatedAt()
                ))
                .toList();
    }
}
