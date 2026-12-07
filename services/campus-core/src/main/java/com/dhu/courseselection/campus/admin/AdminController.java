package com.dhu.courseselection.campus.admin;

import com.dhu.courseselection.campus.audit.AuditLogView;
import com.dhu.courseselection.campus.audit.AuditQueryService;
import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/admin")
@SecurityRequirement(name = "bearerAuth")
public class AdminController {

    private final AuditQueryService auditQueryService;

    public AdminController(AuditQueryService auditQueryService) {
        this.auditQueryService = auditQueryService;
    }

    @GetMapping("/ping")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<Map<String, String>> ping() {
        return ApiResponse.success(
                Map.of("status", "ok", "scope", "admin"),
                TraceIdFilter.currentTraceId()
        );
    }

    @GetMapping("/audit-logs")
    @PreAuthorize("hasAuthority('audit:read')")
    public ApiResponse<List<AuditLogView>> auditLogs() {
        return ApiResponse.success(auditQueryService.latest(), TraceIdFilter.currentTraceId());
    }
}
