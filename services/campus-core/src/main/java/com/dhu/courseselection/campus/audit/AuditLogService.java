package com.dhu.courseselection.campus.audit;

import com.dhu.courseselection.campus.domain.AuditLogEntity;
import com.dhu.courseselection.campus.repository.AuditLogRepository;
import com.dhu.courseselection.common.web.TraceIdFilter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuditLogService {

    private final AuditLogRepository repository;

    public AuditLogService(AuditLogRepository repository) {
        this.repository = repository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(String action, String actor, String outcome, String resource, String details) {
        save(action, actor, outcome, resource, details);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordInCurrentTransaction(String action, String actor, String resource) {
        save(action, actor, "SUCCESS", resource, null);
    }

    private void save(String action, String actor, String outcome, String resource, String details) {
        repository.save(new AuditLogEntity(
                truncate(action, 100),
                normalizeActor(actor),
                truncate(outcome, 32),
                truncate(resource, 255),
                truncate(TraceIdFilter.currentTraceId(), 64),
                details
        ));
    }

    private String normalizeActor(String actor) {
        if (actor == null || actor.isBlank()) {
            return "anonymous";
        }
        return truncate(actor, 64);
    }

    private String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }
}
