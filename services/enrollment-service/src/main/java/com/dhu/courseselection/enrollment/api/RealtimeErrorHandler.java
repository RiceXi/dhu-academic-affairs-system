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
        ErrorCode code = switch (e.code()) {
            case "FULL" -> ErrorCode.ENROLLMENT_FULL;
            case "ROUND_CLOSED" -> ErrorCode.ENROLLMENT_ROUND_CLOSED;
            case "CONFLICT" -> ErrorCode.ENROLLMENT_CONFLICT;
            case "WAITLIST_DISABLED" -> ErrorCode.ENROLLMENT_WAITLIST_DISABLED;
            case "INELIGIBLE" -> ErrorCode.ENROLLMENT_INELIGIBLE;
            case "RATE_LIMITED" -> ErrorCode.ENROLLMENT_RATE_LIMITED;
            case "NOT_FOUND" -> ErrorCode.NOT_FOUND;
            case "FORBIDDEN" -> ErrorCode.FORBIDDEN;
            default -> ErrorCode.ENROLLMENT_UNAVAILABLE;
        };
        var response = ResponseEntity.status(code.httpStatus());
        if (code.httpStatus() == 429 || code.httpStatus() == 503) response.header("Retry-After", "1");
        return response.body(ApiResponse.error(code, code.defaultMessage(), TraceIdFilter.currentTraceId()));
    }
}
