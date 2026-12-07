package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;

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
    public ApiResponse<CurriculumPlan.Draft> find(@PathVariable long id) {
        return ok(plans.get(id));
    }

    private static <T> ApiResponse<T> ok(T value) {
        return ApiResponse.success(value, TraceIdFilter.currentTraceId());
    }
}
