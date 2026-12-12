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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;

import static com.dhu.courseselection.campus.academic.Scheduling.*;

@RestController
@RequestMapping("/api/v1/admin/schedule")
@PreAuthorize("hasAuthority('academic:write')")
@SecurityRequirement(name = "bearerAuth")
class SchedulingController {
    private final SchedulingService schedules;

    SchedulingController(SchedulingService schedules) {
        this.schedules = schedules;
    }

    @PutMapping("/{termCode}/draft")
    @Operation(summary = "保存含校历、节次、教室和上课安排的学期排课草稿")
    public ApiResponse<DraftView> save(@PathVariable String termCode, @Valid @RequestBody DraftRequest request,
                                      Principal actor) {
        return ok(schedules.save(termCode, request, actor.getName()));
    }

    @GetMapping("/{termCode}/draft")
    @Operation(summary = "查看当前草稿和已发布版本")
    public ApiResponse<DraftView> draft(@PathVariable String termCode) {
        return ok(schedules.draft(termCode));
    }

    @GetMapping("/{termCode}/published-week")
    @Operation(summary = "按学期和周次分页查看已发布的上课安排")
    public ApiResponse<PublishedWeek> publishedWeek(@PathVariable String termCode, @RequestParam int week,
            @RequestParam(defaultValue = "") String courseCode, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ok(schedules.publishedWeek(termCode, week, courseCode, page, size));
    }

    @PostMapping("/check")
    @Operation(summary = "检查指定草稿版本的排课冲突")
    public ApiResponse<Check> check(@Valid @RequestBody RevisionRequest request) {
        return ok(schedules.check(request));
    }

    @PostMapping("/publish")
    @Operation(summary = "重新检查排课冲突并发布指定版本")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", useReturnTypeSchema = true,
            description = "发布成功或复用已发布版本")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", useReturnTypeSchema = true,
            description = "存在排课冲突或草稿版本已过期")
    public ResponseEntity<ApiResponse<PublishResult>> publish(@Valid @RequestBody RevisionRequest request,
                                                             Principal actor) {
        var result = schedules.publish(request, actor.getName());
        if (result.publication() == null) {
            var error = ErrorCode.SCHEDULE_CONFLICTS;
            return ResponseEntity.status(HttpStatus.CONFLICT).body(
                    new ApiResponse<>(error.code(), error.defaultMessage(), result, TraceIdFilter.currentTraceId()));
        }
        return ResponseEntity.ok(ok(result));
    }

    @PutMapping("/accounts/{username}")
    @Operation(summary = "将项目账号与已登记的教师或学生关联，供本人查询已发布课表")
    public ApiResponse<Boolean> bind(@PathVariable String username, @Valid @RequestBody BindingRequest request,
                                    Principal actor) {
        return ok(schedules.bind(username, request, actor.getName()));
    }

    private static <T> ApiResponse<T> ok(T value) {
        return ApiResponse.success(value, TraceIdFilter.currentTraceId());
    }
}
