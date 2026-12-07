package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.security.Principal;

@RestController
@RequestMapping("/api/v1/admin/academic/curriculum")
@PreAuthorize("hasAuthority('academic:write')")
@SecurityRequirement(name = "bearerAuth")
class CourseSubstitutionController {
    private final CourseSubstitutions substitutions;

    CourseSubstitutionController(CourseSubstitutions substitutions) {
        this.substitutions = substitutions;
    }

    @GetMapping("/substitutions")
    @Operation(summary = "按年级、专业、方案版本和原课程查询学院确认的替代方案")
    public ApiResponse<CourseSubstitutions.Rule> find(
            @RequestParam @Min(1900) @Max(9999) int gradeYear,
            @RequestParam @NotBlank @Size(max = 64) String majorCode,
            @RequestParam @NotBlank @Size(max = 64) String planVersion,
            @RequestParam @NotBlank @Size(max = 64) String courseCode
    ) {
        return ok(substitutions.find(gradeYear, majorCode, planVersion, courseCode));
    }

    @PutMapping("/plans/{planId}/substitutions/{courseCode}")
    @Operation(summary = "按版本保存或清空一门课的替代方案")
    public ApiResponse<CourseSubstitutions.Rule> save(
            @PathVariable @Positive long planId,
            @PathVariable @NotBlank @Size(max = 64) String courseCode,
            @Valid @RequestBody CourseSubstitutions.Change change,
            Principal actor
    ) {
        return ok(substitutions.save(planId, courseCode, change, actor.getName()));
    }

    @ExceptionHandler({HandlerMethodValidationException.class, MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ApiResponse<Void>> invalidParameter() {
        return ResponseEntity.badRequest().body(ApiResponse.error(ErrorCode.VALIDATION_ERROR,
                "培养方案或课程查询参数不正确", TraceIdFilter.currentTraceId()));
    }

    private static ApiResponse<CourseSubstitutions.Rule> ok(CourseSubstitutions.Rule value) {
        return ApiResponse.success(value, TraceIdFilter.currentTraceId());
    }
}
