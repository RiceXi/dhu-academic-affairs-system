package com.dhu.courseselection.campus.audit;

import java.time.Instant;

public record AuditLogView(
        Long id,
        String action,
        String actor,
        String outcome,
        String resource,
        String traceId,
        String details,
        Instant createdAt
) {
}
