package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping({"/api/v1/admin/academic/enrollment", "/api/v1/internal/academic/enrollment"})
@PreAuthorize("(hasRole('ADMIN') and hasAuthority('academic:read')) or hasAuthority('first-round:facts:read')")
@SecurityRequirement(name = "bearerAuth")
class EnrollmentAcademicFactsController {
    private final EnrollmentAcademicFacts facts;

    EnrollmentAcademicFactsController(EnrollmentAcademicFacts facts) {
        this.facts = facts;
    }

    @GetMapping("/student-binding")
    @Operation(summary = "查找选课主体绑定的教务学生标识")
    public ApiResponse<EnrollmentAcademicFacts.StudentBinding> studentBinding(
            @RequestParam @NotBlank @Size(max = 64) String username) {
        return ApiResponse.success(facts.studentBinding(username), TraceIdFilter.currentTraceId());
    }

    @GetMapping("/terms/{termId}/teaching-classes/{teachingClassId}")
    @Operation(summary = "读取选课规则所用的教学班、面向专业、先修关系、学生档案和已发布时段")
    public ApiResponse<EnrollmentAcademicFacts.ClassFacts> teachingClass(
            @PathVariable @Positive long termId,
            @PathVariable @Positive long teachingClassId,
            @RequestParam(required = false) @Positive Long studentId) {
        return ApiResponse.success(facts.forClass(termId, teachingClassId, studentId), TraceIdFilter.currentTraceId());
    }

    @ExceptionHandler({HandlerMethodValidationException.class, MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ApiResponse<Void>> invalidParameter() {
        return ResponseEntity.badRequest().body(ApiResponse.error(ErrorCode.VALIDATION_ERROR,
                "学期、教学班或学生查询参数不正确", TraceIdFilter.currentTraceId()));
    }

    @ExceptionHandler({CannotCreateTransactionException.class, DataAccessResourceFailureException.class,
            TransientDataAccessException.class})
    public ResponseEntity<ApiResponse<Void>> unavailable() {
        var error = ErrorCode.ENROLLMENT_ACADEMIC_DATA_UNAVAILABLE;
        return ResponseEntity.status(error.httpStatus())
                .body(ApiResponse.error(error, error.defaultMessage(), TraceIdFilter.currentTraceId()));
    }
}
