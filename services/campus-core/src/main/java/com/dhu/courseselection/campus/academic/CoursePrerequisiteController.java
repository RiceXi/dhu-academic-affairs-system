package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

import java.security.Principal;

import static com.dhu.courseselection.campus.academic.CoursePrerequisites.COURSE_CODE;

@RestController
@RequestMapping("/api/v1/admin/academic/courses/{courseCode}/prerequisites")
@PreAuthorize("hasAuthority('academic:write')")
@SecurityRequirement(name = "bearerAuth")
class CoursePrerequisiteController {
    private final CoursePrerequisites prerequisites;

    CoursePrerequisiteController(CoursePrerequisites prerequisites) {
        this.prerequisites = prerequisites;
    }

    @GetMapping
    @Operation(summary = "查询课程直接先修关系与版本")
    public ApiResponse<CoursePrerequisites.Configuration> get(@PathVariable @Pattern(regexp = COURSE_CODE) String courseCode) {
        return ApiResponse.success(prerequisites.get(courseCode), TraceIdFilter.currentTraceId());
    }

    @PutMapping
    @Operation(summary = "按版本替换课程的直接先修课")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", useReturnTypeSchema = true,
            description = "返回保存后的配置与版本")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409",
            description = "版本已变化或新配置会产生循环")
    public ApiResponse<CoursePrerequisites.Configuration> update(
            @PathVariable @Pattern(regexp = COURSE_CODE) String courseCode,
            @Valid @RequestBody CoursePrerequisites.Change change, Principal actor) {
        return ApiResponse.success(prerequisites.update(courseCode, change, actor.getName()), TraceIdFilter.currentTraceId());
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ApiResponse<Void>> invalidCourseCode() {
        return ResponseEntity.badRequest().body(ApiResponse.error(ErrorCode.VALIDATION_ERROR,
                "课程代码格式不正确", TraceIdFilter.currentTraceId()));
    }
}
