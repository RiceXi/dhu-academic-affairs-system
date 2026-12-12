package com.dhu.courseselection.enrollment.api;

import com.dhu.courseselection.enrollment.realtime.RealtimeException;
import com.dhu.courseselection.enrollment.realtime.RealtimeLedger;
import com.dhu.courseselection.enrollment.realtime.Reservation;
import com.dhu.courseselection.enrollment.realtime.events.RealtimeDelivery;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = {RealtimeController.class, RealtimeClassController.class, ConfirmedEnrollmentController.class},
        properties = "enrollment.realtime.enabled=true")
@Import({FirstRoundConfiguration.class, com.dhu.courseselection.common.web.CommonWebAutoConfiguration.class})
class RealtimeHttpTest {
    private static final String KEY = UUID.randomUUID().toString();
    private static final String BASE = "/api/v1/enrollment";
    private static final String BODY = "{\"roundId\":3,\"teachingClassId\":4}";
    private static final Reservation EVENT = new Reservation("demo-id", "demo", "REGISTER", 3,
            "4", 4, "demo-id", "PENDING", null);

    @Autowired MockMvc mvc;
    @MockitoBean RealtimeLedger ledger;
    @MockitoBean RealtimeDelivery delivery;
    @MockitoBean(name = "realtimeDataSource") DataSource source;

    @DynamicPropertySource
    static void issuer(DynamicPropertyRegistry registry) {
        registry.add("JWT_SECRET", () -> KEY);
        registry.add("JWT_ISSUER", () -> "local-test");
    }

    @Test
    void protectsConfirmedClassReadWithStudentAuthority() throws Exception {
        mvc.perform(get(ConfirmedEnrollmentController.PATH)).andExpect(status().isUnauthorized());
        mvc.perform(get(ConfirmedEnrollmentController.PATH)
                        .header("Authorization", bearer("ROLE_STUDENT", "enrollment:write")))
                .andExpect(status().isForbidden());
        mvc.perform(get(ConfirmedEnrollmentController.PATH)
                        .header("Authorization", bearer("ROLE_ADMIN", "enrollment:read")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(source);
    }

    @Test
    void protectsRoundDirectoryAndKeepsExactRoundAndClassIdentifiers() throws Exception {
        String path = BASE + "/realtime-rounds";
        long classId = 9007199254740993L;
        long roundId = 9007199254740995L;
        mvc.perform(get(path).param("termCode", "SYNTHETIC")).andExpect(status().isUnauthorized());
        mvc.perform(get(path).param("termCode", "SYNTHETIC")
                        .header("Authorization", bearer("ROLE_ADMIN", "enrollment:read")))
                .andExpect(status().isForbidden());
        String auth = bearer("ROLE_STUDENT", "enrollment:read");
        mvc.perform(get(path).param("termCode", "SYNTHETIC").param("teachingClassId", "0")
                        .header("Authorization", auth))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
        when(ledger.rounds("SYNTHETIC", classId)).thenReturn(List.of(new RealtimeLedger.RoundWindow(
                roundId, "SECOND", Instant.parse("2026-09-01T00:00:00Z"), Instant.parse("2026-10-01T00:00:00Z"))));
        mvc.perform(get(path).param("termCode", "SYNTHETIC").param("teachingClassId", Long.toString(classId))
                        .header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value(roundId))
                .andExpect(jsonPath("$.data[0].phase").value("SECOND"));
    }

    @Test
    void acceptsOnlyAfterBrokerAcknowledges() throws Exception {
        when(ledger.reserve("demo", "REGISTER", 3, "4", "demo-key")).thenReturn(EVENT);
        doThrow(new RealtimeException("UNAVAILABLE")).doNothing().when(delivery).publish(EVENT);
        submit(BODY, "demo-key").andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("ENROLLMENT_UNAVAILABLE"));
        submit(BODY, "demo-key").andExpect(status().isAccepted())
                .andExpect(header().string("Location", BASE + "/requests/demo-id"))
                .andExpect(jsonPath("$.data.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.data.student").doesNotExist());
    }

    @Test
    void rejectsMissingKeyClientIdentityAndInvalidIdsBeforeReservation() throws Exception {
        submit(BODY, null).andExpect(status().isBadRequest());
        submit("{\"roundId\":3,\"teachingClassId\":4,\"student\":\"other\"}", "k").andExpect(status().isBadRequest());
        submit("{\"roundId\":3,\"teachingClassId\":4.5}", "k").andExpect(status().isBadRequest());
        verifyNoInteractions(ledger, delivery);
    }

    @Test
    void rateLimitedRequestProvidesRetryIntervalAndTrace() throws Exception {
        when(ledger.reserve("demo", "REGISTER", 3, "4", "demo-key")).thenThrow(new RealtimeException("RATE_LIMITED"));
        submit(BODY, "demo-key").andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "1")).andExpect(jsonPath("$.traceId").value("test-trace"));
        verifyNoInteractions(delivery);
    }

    @ParameterizedTest
    @CsvSource({
            "FULL,409,ENROLLMENT_FULL,教学班名额已满",
            "ROUND_CLOSED,409,ENROLLMENT_ROUND_CLOSED,当前轮次未开放或已截止",
            "CONFLICT,409,ENROLLMENT_CONFLICT,请求与当前选课状态或已有幂等请求冲突",
            "WAITLIST_DISABLED,409,ENROLLMENT_WAITLIST_DISABLED,本轮未开放候补",
            "INELIGIBLE,422,ENROLLMENT_INELIGIBLE,不符合本轮教学班的选课条件",
            "RATE_LIMITED,429,ENROLLMENT_RATE_LIMITED,请求过于频繁，请稍后重试",
            "NOT_FOUND,404,COMMON_404,请求的资源不存在",
            "FORBIDDEN,403,AUTH_403,没有访问权限",
            "UNAVAILABLE,503,ENROLLMENT_UNAVAILABLE,选课服务暂不可用，请稍后重试",
            "UNKNOWN,503,ENROLLMENT_UNAVAILABLE,选课服务暂不可用，请稍后重试"
    })
    void realtimeErrorsHaveStableCodesAndLocalizedMessages(String reason, int httpStatus, String code, String message)
            throws Exception {
        when(ledger.reserve("demo", "REGISTER", 3, "4", "demo-key")).thenThrow(new RealtimeException(reason));
        submit(BODY, "demo-key").andExpect(status().is(httpStatus))
                .andExpect(jsonPath("$.code").value(code)).andExpect(jsonPath("$.message").value(message));
    }

    @Test
    void rejectedReceiptIsFinalForQueriesAndSameKeyReplays() throws Exception {
        var rejected = new Reservation("demo-id", "demo", "REGISTER", 3, "4", 4, "demo-id", "REJECTED", null);
        when(ledger.reserve("demo", "REGISTER", 3, "4", "demo-key")).thenReturn(rejected);
        submit(BODY, "demo-key").andExpect(status().isAccepted())
                .andExpect(header().string("Location", BASE + "/requests/demo-id"))
                .andExpect(jsonPath("$.data.status").value("REJECTED"));
        when(ledger.find("demo", "demo-id")).thenReturn(rejected);
        read("/requests/demo-id").andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("REJECTED"));
        verifyNoInteractions(delivery);
        when(ledger.find("demo", "demo-id")).thenReturn(EVENT);
        when(delivery.find("demo", "demo-id")).thenReturn(rejected);
        read("/requests/demo-id").andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("REJECTED"));
    }

    @Test
    void durableStatusIsReadableDuringRedisOutageAndOtherOwnersAreHidden() throws Exception {
        when(ledger.find("demo", "demo-id")).thenThrow(new RealtimeException("UNAVAILABLE"));
        var confirmed = new Reservation("demo-id", "demo", "REGISTER", 3, "4", 4, "demo-id", "CONFIRMED", null);
        when(delivery.find("demo", "demo-id")).thenReturn(confirmed);
        read("/requests/demo-id").andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("CONFIRMED"));
        when(ledger.find("demo", "other-id")).thenThrow(new RealtimeException("FORBIDDEN"));
        read("/requests/other-id").andExpect(status().isNotFound());
        verify(delivery, never()).find("demo", "other-id");
    }

    @Test
    void confirmedReplayDoesNotPublishAndWaitlistReadUsesTheSubject() throws Exception {
        var prior = new Reservation("demo-id", "demo", "REGISTER", 3, "4", 4, "demo-id", "CONFIRMED", null);
        when(ledger.reserve("demo", "REGISTER", 3, "4", "demo-key")).thenReturn(prior);
        submit(BODY, "demo-key").andExpect(status().isAccepted()).andExpect(jsonPath("$.data.status").value("CONFIRMED"));
        when(ledger.waiting("demo", 3, 4)).thenReturn(true);
        read("/waitlist/3/4").andExpect(status().isOk()).andExpect(jsonPath("$.data.waiting").value(true));
        verifyNoInteractions(delivery);
    }

    @Test
    void anonymousAndStudentCannotReadTheAdminRoster() throws Exception {
        String url = "/api/v1/admin/enrollment/classes/4/roster";
        mvc.perform(get(url)).andExpect(status().isUnauthorized());
        mvc.perform(get(url).header("Authorization", bearer("ROLE_STUDENT","enrollment:read")))
                .andExpect(status().isForbidden());
        mvc.perform(get(url).param("limit", "0").header("Authorization", bearer("ROLE_ADMIN","enrollment:read")))
                .andExpect(status().isBadRequest());
        mvc.perform(get(BASE + "/requests/demo-id").header("Authorization", bearer("ROLE_STUDENT","enrollment:write")))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminQueryRejectsMalformedCursorLimitAndReportsDatabaseDowntime() throws Exception {
        String url = "/api/v1/admin/enrollment/classes/4/roster";
        String token = bearer("ROLE_ADMIN", "enrollment:read");
        mvc.perform(get(url).header("Authorization", token).param("limit", "invalid"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COMMON_400"));
        when(source.getConnection()).thenThrow(new java.sql.SQLException("fixture unavailable"));
        mvc.perform(get(url).header("Authorization", token))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(jsonPath("$.code").value("ENROLLMENT_UNAVAILABLE"));
    }

    private ResultActions submit(String body, String key) throws Exception {
        var req = post(BASE + "/registrations").contentType("application/json").content(body)
                .header("Authorization", bearer("ROLE_STUDENT","enrollment:write")).header("X-Trace-Id", "test-trace");
        if (key != null) req.header("Idempotency-Key", key);
        return mvc.perform(req);
    }

    private ResultActions read(String path) throws Exception {
        return mvc.perform(get(BASE + path).header("Authorization", bearer("ROLE_STUDENT","enrollment:read")));
    }

    private static String bearer(String... authorities) throws Exception {
        var claims = new JWTClaimsSet.Builder().issuer("local-test").subject("demo")
                .expirationTime(Date.from(Instant.now().plusSeconds(120))).claim("authorities", List.of(authorities)).build();
        var signed = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        signed.sign(new MACSigner(KEY));
        return "Bearer " + signed.serialize();
    }
}
