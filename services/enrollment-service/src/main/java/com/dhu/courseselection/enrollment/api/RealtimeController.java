package com.dhu.courseselection.enrollment.api;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.web.TraceIdFilter;
import com.dhu.courseselection.enrollment.realtime.RealtimeException;
import com.dhu.courseselection.enrollment.realtime.RealtimeLedger;
import com.dhu.courseselection.enrollment.realtime.Reservation;
import com.dhu.courseselection.enrollment.realtime.events.RealtimeDelivery;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.time.Instant;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(value = "/api/v1/enrollment", produces = "application/json")
@ConditionalOnProperty(name = "enrollment.realtime.enabled", havingValue = "true")
public class RealtimeController {
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9._-]{1,128}");
    private final RealtimeLedger ledger;
    private final RealtimeDelivery delivery;

    public RealtimeController(RealtimeLedger ledger, RealtimeDelivery delivery) {
        this.ledger = ledger;
        this.delivery = delivery;
    }

    @PostMapping(value = "/registrations", consumes = "application/json")
    ResponseEntity<ApiResponse<Receipt>> register(@AuthenticationPrincipal Jwt jwt, @RequestBody JsonNode body,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return submit(jwt, body, key, "REGISTER");
    }

    @PostMapping(value = "/withdrawals", consumes = "application/json")
    ResponseEntity<ApiResponse<Receipt>> withdraw(@AuthenticationPrincipal Jwt jwt, @RequestBody JsonNode body,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return submit(jwt, body, key, "WITHDRAW");
    }

    @PostMapping(value = "/waitlist", consumes = "application/json")
    ResponseEntity<ApiResponse<Receipt>> join(@AuthenticationPrincipal Jwt jwt, @RequestBody JsonNode body,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return submit(jwt, body, key, "WAITLIST");
    }

    @PostMapping(value = "/waitlist/cancellations", consumes = "application/json")
    ResponseEntity<ApiResponse<Receipt>> cancel(@AuthenticationPrincipal Jwt jwt, @RequestBody JsonNode body,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return submit(jwt, body, key, "CANCEL_WAITLIST");
    }

    private ResponseEntity<ApiResponse<Receipt>> submit(Jwt jwt, JsonNode body, String key, String operation) {
        identifier(key);
        if (!body.isObject() || body.size() != 2) throw invalid();
        long roundId = positive(body.path("roundId"));
        String target = operation.equals("WITHDRAW") ? identifier(body.path("enrollmentId").textValue())
                : Long.toString(positive(body.path("teachingClassId")));
        Reservation result = ledger.reserve(jwt.getSubject(), operation, roundId, target, key);
        String status = result.status();
        if (status.equals("PENDING")) {
            delivery.publish(result);
            status = "ACCEPTED";
        }
        return ResponseEntity.accepted().location(URI.create("/api/v1/enrollment/requests/" + result.requestId()))
                .body(success(Receipt.of(result, status)));
    }

    @GetMapping("/requests/{requestId}")
    ApiResponse<Receipt> status(@AuthenticationPrincipal Jwt jwt, @PathVariable String requestId) {
        identifier(requestId);
        Reservation cached = null;
        boolean cacheUnavailable = false;
        try {
            cached = ledger.find(jwt.getSubject(), requestId);
        } catch (RealtimeException e) {
            switch (e.code()) {
                case "FORBIDDEN" -> throw new RealtimeException("NOT_FOUND");
                case "UNAVAILABLE" -> cacheUnavailable = true;
                case "NOT_FOUND" -> { }
                default -> throw e;
            }
        }
        if (cached != null && "CONFIRMED".equals(cached.status())) {
            return success(Receipt.of(cached, cached.status()));
        }
        Reservation durable = delivery.find(jwt.getSubject(), requestId);
        if (durable != null && jwt.getSubject().equals(durable.student())) {
            return success(Receipt.of(durable, durable.status()));
        }
        if (cached != null) return success(Receipt.of(cached, cached.status()));
        throw new RealtimeException(cacheUnavailable ? "UNAVAILABLE" : "NOT_FOUND");
    }

    @GetMapping("/waitlist/{roundId}/{teachingClassId}")
    ApiResponse<Membership> membership(@AuthenticationPrincipal Jwt jwt,
            @PathVariable long roundId, @PathVariable long teachingClassId) {
        if (roundId <= 0 || teachingClassId <= 0) throw invalid();
        return success(new Membership(roundId, teachingClassId,
                ledger.waiting(jwt.getSubject(), roundId, teachingClassId)));
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ApiResponse<Void>> storeUnavailable() {
        return failure(new RealtimeException("UNAVAILABLE"));
    }

    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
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

    private static long positive(JsonNode node) {
        if (!node.isIntegralNumber() || !node.canConvertToLong() || node.longValue() <= 0) throw invalid();
        return node.longValue();
    }

    private static String identifier(String value) {
        if (value == null || !IDENTIFIER.matcher(value).matches()) throw invalid();
        return value;
    }

    private static BusinessException invalid() {
        return new BusinessException(ErrorCode.VALIDATION_ERROR);
    }

    private static <T> ApiResponse<T> success(T data) {
        return ApiResponse.success(data, TraceIdFilter.currentTraceId());
    }

    public record Membership(long roundId, long teachingClassId, boolean waiting) {}

    public record Receipt(String requestId, String operation, long roundId, long teachingClassId,
                          String enrollmentId, String status, Instant releaseAt) {
        static Receipt of(Reservation event, String status) {
            return new Receipt(event.requestId(), event.operation(), event.roundId(), event.teachingClassId(),
                    event.enrollmentId(), status.equals("PENDING") ? "PROCESSING" : status,
                    event.releaseAt() == null ? null : Instant.ofEpochMilli(event.releaseAt()));
        }
    }
}
