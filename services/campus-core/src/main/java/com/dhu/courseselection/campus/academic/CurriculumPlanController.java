package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/v1/admin/academic/curriculum/plans")
@PreAuthorize("hasAuthority('academic:write')")
@SecurityRequirement(name = "bearerAuth")
class CurriculumPlanController {
    private final CurriculumPlanService plans;

    CurriculumPlanController(CurriculumPlanService plans) {
        this.plans = plans;
    }

    @PostMapping("/preview")
    @Operation(summary = "预览培养方案差异与复核项")
    public ApiResponse<CurriculumPlan.Preview> preview(@Valid @RequestBody CurriculumPlan.DraftRequest request) {
        return ok(plans.preview(request));
    }

    @PostMapping
    @Operation(summary = "事务性保存培养方案草稿，同内容可重复提交")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", useReturnTypeSchema = true,
            description = "复用已保存的草稿")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", useReturnTypeSchema = true,
            description = "创建培养方案草稿")
    public ResponseEntity<ApiResponse<CurriculumPlan.SaveResult>> create(
            @Valid @RequestBody CurriculumPlan.DraftRequest request, Principal actor
    ) {
        var result = plans.save(request, actor.getName());
        return ResponseEntity.status(result.reused() ? HttpStatus.OK : HttpStatus.CREATED).body(ok(result));
    }

    @GetMapping("/{id}")
    @Operation(summary = "读取培养方案、课程快照与来源")
    public ApiResponse<CurriculumPlan.Draft> find(@PathVariable @Positive long id) {
        return ok(plans.get(id));
    }

    @GetMapping
    @Operation(summary = "按专业和入学年级列出培养方案版本")
    public ApiResponse<List<CurriculumPlan.Version>> versions(
            @RequestParam @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]{0,39}") String majorCode,
            @RequestParam @Min(1900) @Max(9999) int gradeYear
    ) {
        return ok(plans.versions(majorCode, gradeYear));
    }

    @PostMapping("/{id}/publish")
    @Operation(summary = "以当前发布版本为基线发布指定培养方案草稿")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", useReturnTypeSchema = true,
            description = "发布草稿或复用当前发布版本")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409",
            description = "发布基线已变化或指定版本不是草稿")
    public ApiResponse<CurriculumPlan.Version> publish(@PathVariable @Positive long id,
                                                     @Valid @RequestBody CurriculumPlan.PublishRequest request,
                                                     Principal actor) {
        return ok(plans.publish(id, request.basePlanId(), actor.getName()));
    }

    @ExceptionHandler({HandlerMethodValidationException.class, MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ApiResponse<Void>> invalidParameter() {
        return ResponseEntity.badRequest().body(ApiResponse.error(ErrorCode.VALIDATION_ERROR,
                "培养方案查询或发布参数不正确", TraceIdFilter.currentTraceId()));
    }

    private static <T> ApiResponse<T> ok(T value) {
        return ApiResponse.success(value, TraceIdFilter.currentTraceId());
    }
}
