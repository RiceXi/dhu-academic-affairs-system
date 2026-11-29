package com.dhu.courseselection.enrollment.api;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.web.TraceIdFilter;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/enrollment")
public class EnrollmentPingController {

    @GetMapping("/ping")
    public ApiResponse<Map<String, String>> ping() {
        return ApiResponse.success(
                Map.of("service", "enrollment-service", "status", "ready"),
                TraceIdFilter.currentTraceId()
        );
    }
}
