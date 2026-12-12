package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.PageResponse;
import com.dhu.courseselection.common.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

@RestController
@SecurityRequirement(name = "bearerAuth")
class AcademicExtrasController {
    private final AcademicExtras extras;

    AcademicExtrasController(AcademicExtras extras) {
        this.extras = extras;
    }

    @GetMapping("/api/v1/notices")
    @PreAuthorize("hasAnyRole('ADMIN','STUDENT','TEACHER')")
    @Operation(summary = "分页查询有效学期的已发布教务公告")
    public ApiResponse<PageResponse<AcademicExtras.Notice>> notices(
            @RequestParam(defaultValue = "") String termCode, @RequestParam(defaultValue = "1") int page) {
        return ok(extras.notices(termCode, page));
    }

    @PostMapping("/api/v1/admin/academic/notices")
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('academic:write')")
    @Operation(summary = "发布学期公告，同一请求编号和内容可安全重试")
    public ApiResponse<AcademicExtras.Notice> publish(@Valid @RequestBody NoticeRequest body, Principal actor) {
        return ok(extras.publish(body.termCode(), body.requestId(), body.title(), body.body(), actor.getName()));
    }

    @GetMapping("/api/v1/textbooks/me")
    @PreAuthorize("hasRole('STUDENT') and hasAuthority('enrollment:read')")
    @Operation(summary = "查询本人已确认教学班的教材意向")
    public ApiResponse<List<AcademicExtras.Textbook>> textbooks(@RequestParam String termCode, Principal actor,
            @AuthenticationPrincipal Jwt jwt) {
        return ok(extras.textbooks(termCode, actor.getName(), jwt.getTokenValue()));
    }

    @PutMapping("/api/v1/textbooks/me/{classId}")
    @PreAuthorize("hasRole('STUDENT') and hasAuthority('enrollment:read')")
    @Operation(summary = "登记或更新本人已确认教学班的教材意向")
    public ApiResponse<Choice> saveTextbook(@PathVariable @Positive long classId, @Valid @RequestBody Choice body,
            Principal actor, @AuthenticationPrincipal Jwt jwt) {
        extras.saveTextbook(classId, body.wantsTextbook(), actor.getName(), jwt.getTokenValue());
        return ok(body);
    }

    @GetMapping("/api/v1/admin/academic/statistics")
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('academic:read')")
    @Operation(summary = "分页查询学期课程容量、导入人数和教材意向统计")
    public ApiResponse<PageResponse<AcademicExtras.Statistics>> statistics(
            @RequestParam String termCode, @RequestParam(defaultValue = "1") int page) {
        return ok(extras.statistics(termCode, page));
    }

    @GetMapping(value = "/api/v1/admin/academic/statistics/export", produces = "text/csv")
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('academic:read')")
    @Operation(summary = "导出该学期的课程汇总 CSV")
    public ResponseEntity<String> export(@RequestParam String termCode) {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=academic-statistics.csv")
                .body(extras.statisticsCsv(termCode));
    }

    private static <T> ApiResponse<T> ok(T data) {
        return ApiResponse.success(data, TraceIdFilter.currentTraceId());
    }

    record NoticeRequest(@NotBlank @Size(max = 40) String termCode, @NotNull UUID requestId,
                         @NotBlank @Size(max = 120) String title, @NotBlank @Size(max = 2000) String body) {}

    record Choice(@NotNull Boolean wantsTextbook) {}
}
