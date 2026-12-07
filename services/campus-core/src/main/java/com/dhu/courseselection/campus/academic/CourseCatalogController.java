package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.security.Principal;

@RestController
@RequestMapping("/api/v1/admin/academic/catalog/batches")
@PreAuthorize("hasAuthority('academic:write')")
@SecurityRequirement(name = "bearerAuth")
class CourseCatalogController {
    private final CourseCatalogService catalog;

    CourseCatalogController(CourseCatalogService catalog) {
        this.catalog = catalog;
    }

    @PostMapping
    @Operation(summary = "保存审核通过的学期开课目录批次")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", useReturnTypeSchema = true,
            description = "复用已导入的课程目录")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", useReturnTypeSchema = true,
            description = "创建课程目录批次")
    public ResponseEntity<ApiResponse<CourseCatalogService.ImportResult>> save(
            @Valid @RequestBody CourseCatalogService.ImportRequest request, Principal actor) {
        var result = catalog.save(request, actor.getName());
        return ResponseEntity.status(result.reused() ? HttpStatus.OK : HttpStatus.CREATED)
                .body(ApiResponse.success(result, TraceIdFilter.currentTraceId()));
    }

    @GetMapping("/{batchId}")
    @Operation(summary = "分页查询课程目录批次及其来源")
    public ApiResponse<CourseCatalogService.Detail> get(@PathVariable long batchId,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(catalog.get(batchId, page, size), TraceIdFilter.currentTraceId());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> invalidParameter(MethodArgumentTypeMismatchException exception) {
        return ResponseEntity.badRequest().body(ApiResponse.error(ErrorCode.VALIDATION_ERROR,
                exception.getName() + " 格式不正确", TraceIdFilter.currentTraceId()));
    }
}
