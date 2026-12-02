package com.dhu.courseselection.enrollment.api;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.web.TraceIdFilter;
import com.dhu.courseselection.enrollment.selection.FirstRound;
import com.dhu.courseselection.enrollment.selection.FirstRoundIntents;
import com.dhu.courseselection.enrollment.selection.FirstRoundLookup;
import com.dhu.courseselection.enrollment.selection.StudentIdentityLookup;
import com.dhu.courseselection.enrollment.selection.SubmittedIntent;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@RestController
@ConditionalOnProperty(name = "enrollment.first-round.enabled", havingValue = "true")
public class FirstRoundSubmissionController {
    static final String PATH = "/api/v1/enrollment/intents";
    private final StudentIdentityLookup students;
    private final FirstRoundLookup rounds;
    private final FirstRoundIntents intents;

    public FirstRoundSubmissionController(StudentIdentityLookup students, FirstRoundLookup rounds,
                                          FirstRoundIntents intents) {
        this.students = students;
        this.rounds = rounds;
        this.intents = intents;
    }

    @PostMapping(path = PATH, consumes = "application/json", produces = "application/json")
    public ApiResponse<Receipt> submit(@AuthenticationPrincipal Jwt principal, @RequestBody JsonNode body) {
        if (!body.isObject() || body.size() != 2) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR);
        }
        long roundId = positiveId(body.path("roundId"));
        long teachingClassId = positiveId(body.path("teachingClassId"));
        long studentId = students.findStudentId(principal.getSubject())
                .orElseThrow(() -> new BusinessException(ErrorCode.FORBIDDEN));
        FirstRound round = rounds.find(roundId).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        SubmittedIntent result;
        try {
            result = intents.submit(round, studentId, teachingClassId);
        } catch (FirstRoundIntents.Rejected rejected) {
            throw new BusinessException(switch (rejected.reason()) {
                case ROUND_CLOSED -> ErrorCode.ENROLLMENT_ROUND_CLOSED;
                case INELIGIBLE -> ErrorCode.ENROLLMENT_INELIGIBLE;
                case ACADEMIC_DATA_UNAVAILABLE -> ErrorCode.ENROLLMENT_ACADEMIC_DATA_UNAVAILABLE;
                case CLASS_NOT_FOUND -> ErrorCode.NOT_FOUND;
            });
        }
        return ApiResponse.success(new Receipt(result.key().roundId(), result.key().teachingClassId(),
                "SUBMITTED", result.ruleVersion(), result.submittedAt()), TraceIdFilter.currentTraceId());
    }

    private static long positiveId(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR);
        }
        return value.longValue();
    }

    public record Receipt(long roundId, long teachingClassId, String status, long ruleVersion, Instant submittedAt) {}
}
