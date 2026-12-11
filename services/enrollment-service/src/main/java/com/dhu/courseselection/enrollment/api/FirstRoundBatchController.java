package com.dhu.courseselection.enrollment.api;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.web.TraceIdFilter;
import com.dhu.courseselection.enrollment.selection.StudentIdentityLookup;
import com.dhu.courseselection.enrollment.selection.allocation.FirstRoundAllocation;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnProperty(prefix = "enrollment.first-round", name = {"enabled", "jdbc-url"})
class FirstRoundBatchController {
    private static final String ADMIN = "/api/v1/admin/enrollment/first-rounds/{roundId}";
    private final FirstRoundAllocation allocation;
    private final StudentIdentityLookup identities;

    FirstRoundBatchController(FirstRoundAllocation allocation, StudentIdentityLookup identities) {
        this.allocation = allocation;
        this.identities = identities;
    }

    @PostMapping(ADMIN + "/draw")
    ApiResponse<FirstRoundAllocation.Batch> draw(@PathVariable long roundId, @AuthenticationPrincipal Jwt user) {
        positive(roundId);
        return success(allocation.draw(roundId, user.getSubject()));
    }

    @PostMapping(ADMIN + "/publish")
    ApiResponse<FirstRoundAllocation.Batch> publish(@PathVariable long roundId, @AuthenticationPrincipal Jwt user) {
        positive(roundId);
        return success(allocation.publish(roundId, user.getSubject()));
    }

    @GetMapping("/api/v1/enrollment/first-rounds/{roundId}/results")
    ApiResponse<FirstRoundAllocation.StudentResults> results(@PathVariable long roundId, @AuthenticationPrincipal Jwt user) {
        positive(roundId);
        long student = identities.findStudentId(user.getSubject())
                .orElseThrow(() -> new BusinessException(ErrorCode.FORBIDDEN));
        return success(allocation.results(roundId, student));
    }

    @GetMapping(ADMIN + "/preview")
    ApiResponse<FirstRoundAllocation.Handoff> preview(@PathVariable long roundId,
            @RequestParam(defaultValue = "0") long after, @RequestParam(defaultValue = "100") int limit) {
        validatePage(roundId, after, limit);
        return success(allocation.preview(roundId, after, limit));
    }

    @GetMapping(ADMIN + "/handoff")
    ApiResponse<FirstRoundAllocation.Handoff> handoff(@PathVariable long roundId,
            @RequestParam(defaultValue = "0") long after, @RequestParam(defaultValue = "100") int limit) {
        validatePage(roundId, after, limit);
        return success(allocation.handoff(roundId, after, limit));
    }

    @GetMapping(ADMIN + "/classes/{classId}/winners")
    ApiResponse<List<Long>> winners(@PathVariable long roundId, @PathVariable long classId,
            @RequestParam(defaultValue = "0") long after, @RequestParam(defaultValue = "100") int limit) {
        validatePage(roundId, after, limit);
        positive(classId);
        return success(allocation.winners(roundId, classId, after, limit));
    }

    @ExceptionHandler(FirstRoundAllocation.Rejected.class)
    ResponseEntity<ApiResponse<Void>> rejected(FirstRoundAllocation.Rejected failure) {
        return error(switch (failure.reason()) {
            case ROUND_NOT_FOUND -> ErrorCode.NOT_FOUND;
            case INPUT_UNAVAILABLE -> ErrorCode.ENROLLMENT_ACADEMIC_DATA_UNAVAILABLE;
            case ROUND_NOT_FROZEN, NOT_DRAWN, NOT_PUBLISHED -> ErrorCode.CONFLICT;
        });
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiResponse<Void>> invalidParameter() {
        return error(ErrorCode.VALIDATION_ERROR);
    }

    private static ResponseEntity<ApiResponse<Void>> error(ErrorCode code) {
        return ResponseEntity.status(code.httpStatus())
                .body(ApiResponse.error(code, code.defaultMessage(), TraceIdFilter.currentTraceId()));
    }

    static void positive(long id) {
        if (id <= 0) throw new BusinessException(ErrorCode.VALIDATION_ERROR);
    }

    private static void validatePage(long roundId, long after, int limit) {
        positive(roundId);
        if (after < 0 || limit < 1 || limit > 500) throw new BusinessException(ErrorCode.VALIDATION_ERROR);
    }

    private static <T> ApiResponse<T> success(T result) {
        return ApiResponse.success(result, TraceIdFilter.currentTraceId());
    }
}
