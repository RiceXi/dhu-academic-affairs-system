package com.dhu.courseselection.enrollment.api;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.web.TraceIdFilter;
import com.dhu.courseselection.enrollment.realtime.RealtimeException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = {RealtimeController.class, RealtimeClassController.class})
class RealtimeErrorHandler {
    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ApiResponse<Void>> storeUnavailable() {
        return failure(new RealtimeException("UNAVAILABLE"));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiResponse<Void>> invalidPath() {
        return ResponseEntity.badRequest().body(ApiResponse.error(ErrorCode.VALIDATION_ERROR,
                ErrorCode.VALIDATION_ERROR.defaultMessage(), TraceIdFilter.currentTraceId()));
    }

    @ExceptionHandler(RealtimeException.class)
    ResponseEntity<ApiResponse<Void>> failure(RealtimeException e) {
        int status = switch (e.code()) {
            case "FULL", "ROUND_CLOSED", "CONFLICT", "WAITLIST_DISABLED" -> 409;
            case "INELIGIBLE" -> 422;
            case "RATE_LIMITED" -> 429;
            case "NOT_FOUND" -> 404;
            case "FORBIDDEN" -> 403;
            default -> 503;
        };
        String code = switch (status) {
            case 404 -> "COMMON_404";
            case 403 -> "AUTH_403";
            case 503 -> "ENROLLMENT_UNAVAILABLE";
            default -> "ENROLLMENT_" + e.code();
        };
        var response = ResponseEntity.status(status);
        if (status == 429 || status == 503) response.header("Retry-After", "1");
        return response.body(new ApiResponse<>(code, code, null, TraceIdFilter.currentTraceId()));
    }
}
