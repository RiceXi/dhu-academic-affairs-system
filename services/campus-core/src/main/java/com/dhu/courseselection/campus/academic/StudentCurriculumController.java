package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;

@RestController
@RequestMapping("/api/v1/curriculum")
@PreAuthorize("hasRole('STUDENT')")
@SecurityRequirement(name = "bearerAuth")
class StudentCurriculumController {
    private final CurriculumPlanService plans;

    StudentCurriculumController(CurriculumPlanService plans) {
        this.plans = plans;
    }

    @GetMapping("/me")
    @Operation(summary = "读取本人专业和入学年级的已发布培养方案")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", useReturnTypeSchema = true,
            description = "本人适用的已发布培养方案")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
            description = "没有有效档案绑定或适用的已发布版本")
    public ApiResponse<CurriculumPlan.PublishedPlan> find(Principal actor) {
        return ApiResponse.success(plans.publishedForStudent(actor.getName()), TraceIdFilter.currentTraceId());
    }
}
