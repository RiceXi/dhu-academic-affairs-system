package com.dhu.courseselection.campus.security;

import com.dhu.courseselection.campus.audit.AuditLogService;
import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.web.TraceIdFilter;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice
public class SecurityMethodExceptionHandler {

    private final AuditLogService auditLogService;

    public SecurityMethodExceptionHandler(AuditLogService auditLogService) {
        this.auditLogService = auditLogService;
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResponse<Void>> handleAccessDenied(AccessDeniedException exception,
                                                                 Authentication authentication) {
        String actor = authentication == null ? "anonymous" : authentication.getName();
        auditLogService.record("ACCESS_DENIED", actor, "DENIED", "method-security", exception.getMessage());
        return ResponseEntity.status(ErrorCode.FORBIDDEN.httpStatus())
                .body(ApiResponse.error(
                        ErrorCode.FORBIDDEN,
                        ErrorCode.FORBIDDEN.defaultMessage(),
                        TraceIdFilter.currentTraceId()
                ));
    }
}
