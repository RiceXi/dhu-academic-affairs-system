package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.api.PageResponse;
import com.dhu.courseselection.common.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.BindingResult;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.MissingServletRequestParameterException;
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

    @GetMapping
    @Operation(summary = "按学期分页查询已保存的课程目录批次")
    public ApiResponse<PageResponse<CourseCatalogService.BatchSummary>> list(
            @Parameter(example = "20262027A") @RequestParam String termCode,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(catalog.list(termCode, page, size), TraceIdFilter.currentTraceId());
    }

    @PostMapping("/preview")
    @Operation(summary = "预览待导入课程与同学期历史批次的差异及待复核项")
    public ApiResponse<CourseCatalogService.Preview> preview(
            @Valid @RequestBody CourseCatalogService.ImportRequest request, BindingResult validation,
            @Parameter(example = "21") @RequestParam(required = false) Long baseBatchId) {
        var preview = validation.hasErrors()
                ? CourseCatalogService.Preview.invalid(baseBatchId, validation.getFieldErrors().stream()
                        .map(error -> new CourseCatalogService.Review(error.getField(), "INVALID_FIELD", null)).toList())
                : catalog.preview(request, baseBatchId);
        return ApiResponse.success(preview, TraceIdFilter.currentTraceId());
    }

    @GetMapping("/{batchId}")
    @Operation(summary = "分页查询课程目录批次及其来源")
    public ApiResponse<CourseCatalogService.Detail> get(@PathVariable long batchId,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(catalog.get(batchId, page, size), TraceIdFilter.currentTraceId());
    }

    @PostMapping("/{batchId}/rollback")
    @Operation(summary = "回滚课程目录批次", description = "保留快照与来源记录。撤销当前批次后使用同学期最近的有效批次。重复调用返回已有结果。")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", useReturnTypeSchema = true,
            description = "已回滚或此前已回滚")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "课程目录批次不存在")
    public ApiResponse<CourseCatalogService.RollbackResult> rollback(@PathVariable long batchId, Principal actor) {
        return ApiResponse.success(catalog.rollback(batchId, actor.getName()), TraceIdFilter.currentTraceId());
    }

    @ExceptionHandler({MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class})
    public ResponseEntity<ApiResponse<Void>> invalidParameter() {
        return ResponseEntity.badRequest().body(ApiResponse.error(ErrorCode.VALIDATION_ERROR,
                "学期、批次或分页参数不正确", TraceIdFilter.currentTraceId()));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> unsupportedMedia() {
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).body(ApiResponse.error(
                ErrorCode.UNSUPPORTED_MEDIA_TYPE, "课程目录只接受预处理后的 JSON", TraceIdFilter.currentTraceId()));
    }
}
