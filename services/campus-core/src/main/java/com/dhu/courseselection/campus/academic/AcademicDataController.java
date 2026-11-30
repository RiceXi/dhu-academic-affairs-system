package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.api.PageResponse;
import com.dhu.courseselection.common.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.security.Principal;

@RestController
@RequestMapping("/api/v1/admin/academic/{resource}")
@PreAuthorize("hasAuthority('academic:write')")
@SecurityRequirement(name = "bearerAuth")
class AcademicDataController {

    private final AcademicDataService academic;

    AcademicDataController(AcademicDataService academic) {
        this.academic = academic;
    }

    @GetMapping
    @Operation(summary = "分页查询教务基础数据，可按编号精确筛选")
    public ApiResponse<PageResponse<AcademicRecord>> list(
            @Parameter(schema = @Schema(allowableValues = {
                    "terms", "departments", "majors", "class-groups", "students", "teachers"
            })) @PathVariable String resource,
            @RequestParam(required = false) String code,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return success(academic.list(AcademicResource.fromPath(resource), code, page, size));
    }

    @GetMapping("/{id}")
    @Operation(summary = "查询一条教务基础数据")
    public ApiResponse<AcademicRecord> get(@PathVariable String resource, @PathVariable long id) {
        return success(academic.get(AcademicResource.fromPath(resource), id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "新增教务基础数据")
    public ApiResponse<AcademicRecord> create(
            @PathVariable String resource, @Valid @RequestBody AcademicRecord.WriteRequest request, Principal actor
    ) {
        return success(academic.create(AcademicResource.fromPath(resource), request, actor.getName()));
    }

    @PutMapping("/{id}")
    @Operation(summary = "更新或停用教务基础数据，编号保持不变")
    public ApiResponse<AcademicRecord> update(
            @PathVariable String resource, @PathVariable long id,
            @Valid @RequestBody AcademicRecord.WriteRequest request, Principal actor
    ) {
        return success(academic.update(AcademicResource.fromPath(resource), id, request, actor.getName()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> invalidParameter(MethodArgumentTypeMismatchException exception) {
        return ResponseEntity.badRequest().body(ApiResponse.error(
                ErrorCode.VALIDATION_ERROR, exception.getName() + " 格式不正确", TraceIdFilter.currentTraceId()
        ));
    }

    private static <T> ApiResponse<T> success(T result) {
        return ApiResponse.success(result, TraceIdFilter.currentTraceId());
    }
}
