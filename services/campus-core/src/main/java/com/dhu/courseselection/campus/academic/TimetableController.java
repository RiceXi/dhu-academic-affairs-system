package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.security.Principal;

@RestController
@RequestMapping("/api/v1/timetables")
@SecurityRequirement(name = "bearerAuth")
class TimetableController {
    private final SchedulingService schedules;

    TimetableController(SchedulingService schedules) {
        this.schedules = schedules;
    }

    @GetMapping("/me")
    @Operation(summary = "按登录身份和周次读取已发布课表")
    public ApiResponse<Scheduling.Timetable> timetable(@RequestParam String termCode, @RequestParam int week,
                                                       Principal actor, @AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.success(schedules.timetable(termCode, week, actor.getName(),
                        jwt == null ? null : jwt.getTokenValue()),
                TraceIdFilter.currentTraceId());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> invalidParameter(MethodArgumentTypeMismatchException exception) {
        return ResponseEntity.badRequest().body(ApiResponse.error(ErrorCode.VALIDATION_ERROR,
                exception.getName() + " 格式不正确", TraceIdFilter.currentTraceId()));
    }
}
