package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.api.PageResponse;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.security.Principal;

@RestController
@RequestMapping("/api/v1/admin/academic/teaching/tasks")
@PreAuthorize("hasAuthority('academic:write')")
@SecurityRequirement(name = "bearerAuth")
class TeachingTaskController {
    private final TeachingTaskService tasks;

    TeachingTaskController(TeachingTaskService tasks) {
        this.tasks = tasks;
    }

    @PostMapping
    @Operation(summary = "保存单门课程的教学任务草稿和全部教学班")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", useReturnTypeSchema = true,
            description = "复用已保存的草稿")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", useReturnTypeSchema = true,
            description = "创建教学任务草稿")
    public ResponseEntity<ApiResponse<TeachingTask.Result>> save(
            @Valid @RequestBody TeachingTask.Request request, Principal actor
    ) {
        var result = tasks.save(request, actor.getName());
        return ResponseEntity.status(result.reused() ? HttpStatus.OK : HttpStatus.CREATED).body(ok(result));
    }

    @GetMapping
    @Operation(summary = "分页查询学期教学任务，可选课程编号过滤")
    public ApiResponse<PageResponse<TeachingTask.Summary>> list(
            @RequestParam String termCode, @RequestParam(required = false) String courseCode,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size
    ) {
        return ok(tasks.list(termCode, courseCode, page, size));
    }

    @GetMapping("/{id}")
    @Operation(summary = "查询教学任务、各教学班和分段上课安排")
    public ApiResponse<TeachingTask.Detail> get(@PathVariable long id) {
        return ok(tasks.get(id));
    }

    @PutMapping("/{taskId}/classes/{classId}")
    @Operation(summary = "按版本修改尚未发布课表的教学班草稿")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", useReturnTypeSchema = true,
            description = "返回已保存的教学班草稿和版本")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409",
            description = "草稿版本已变化或该学期已发布课表")
    public ApiResponse<TeachingTask.ClassDetail> editClass(@PathVariable long taskId, @PathVariable long classId,
                                                         @Valid @RequestBody TeachingTask.ClassEdit request,
                                                         Principal actor) {
        return ok(tasks.editClass(taskId, classId, request, actor.getName()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> invalidParameter(MethodArgumentTypeMismatchException exception) {
        return ResponseEntity.badRequest().body(ApiResponse.error(
                ErrorCode.VALIDATION_ERROR, exception.getName() + " 格式不正确", TraceIdFilter.currentTraceId()
        ));
    }

    private static <T> ApiResponse<T> ok(T value) {
        return ApiResponse.success(value, TraceIdFilter.currentTraceId());
    }
}
