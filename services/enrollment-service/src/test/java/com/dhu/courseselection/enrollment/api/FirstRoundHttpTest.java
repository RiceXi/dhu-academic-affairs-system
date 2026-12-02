package com.dhu.courseselection.enrollment.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"enrollment.first-round.enabled=true", "demo.student=demo-user"})
@AutoConfigureMockMvc
@Import(FirstRoundFixtureServer.Adapters.class)
class FirstRoundHttpTest {
    private static final String KEY = UUID.randomUUID().toString();
    private static final List<String> STUDENT = List.of("ROLE_STUDENT", "enrollment:write");
    private static final String VALID = "{\"roundId\":101,\"teachingClassId\":205}";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @DynamicPropertySource
    static void issuer(DynamicPropertyRegistry registry) {
        registry.add("JWT_SECRET", () -> KEY);
        registry.add("JWT_ISSUER", () -> "demo-campus");
    }

    @Test
    void anonymousSubmissionGetsThePlatformErrorEnvelope() throws Exception {
        error(submit(null, VALID), 401, "AUTH_401");
    }

    @Test
    void requiresCampusSignatureIssuerExpiryAndStudentWritePermission() throws Exception {
        error(submit(token(UUID.randomUUID().toString(), "demo-campus", STUDENT, 120), VALID), 401, "AUTH_401");
        error(submit(token(KEY, "demo-other", STUDENT, 120), VALID), 401, "AUTH_401");
        error(submit(token(KEY, "demo-campus", STUDENT, -180), VALID), 401, "AUTH_401");
        error(submit(token(KEY, "demo-campus", List.of("ROLE_STUDENT"), 120), VALID), 403, "AUTH_403");
        error(submit(token(KEY, "demo-campus", List.of("enrollment:write"), 120), VALID), 403, "AUTH_403");
    }

    @Test
    void returnsTheSameReceiptOnRetryAndDerivesStudentFromSubject() throws Exception {
        var jwt = token(KEY, "demo-campus", STUDENT, 120);
        var first = submit(jwt, VALID).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK")).andExpect(jsonPath("$.traceId").value("demo-trace"))
                .andExpect(jsonPath("$.data.status").value("SUBMITTED")).andExpect(jsonPath("$.data.roundId").value(101))
                .andExpect(jsonPath("$.data.teachingClassId").value(205)).andExpect(jsonPath("$.data.ruleVersion").value(3))
                .andExpect(jsonPath("$.data.submittedAt").isString()).andExpect(jsonPath("$.data.studentId").doesNotExist())
                .andReturn().getResponse();
        var retry = submit(jwt, VALID).andExpect(status().isOk()).andReturn().getResponse();
        assertEquals(json.readTree(first.getContentAsByteArray()).get("data"),
                json.readTree(retry.getContentAsByteArray()).get("data"));
    }

    @ParameterizedTest
    @CsvSource({"404,205,404,COMMON_404", "101,999,404,COMMON_404",
            "100,205,409,ENROLLMENT_ROUND_CLOSED", "101,206,422,ENROLLMENT_INELIGIBLE",
            "101,207,503,ENROLLMENT_ACADEMIC_DATA_UNAVAILABLE"})
    void mapsDomainOutcomes(int round, int course, int status, String code) throws Exception {
        var body = "{\"roundId\":%d,\"teachingClassId\":%d}".formatted(round, course);
        error(submit(token(KEY, "demo-campus", STUDENT, 120), body), status, code);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "null", "{\"roundId\":101,\"teachingClassId\":0}",
            "{\"roundId\":101,\"teachingClassId\":205,\"studentId\":22}",
            "{\"roundId\":101.5,\"teachingClassId\":205}", "{\"roundId\":\"101\",\"teachingClassId\":205}"})
    void rejectsInvalidBodies(String body) throws Exception {
        error(submit(token(KEY, "demo-campus", STUDENT, 120), body), 400, "COMMON_400");
    }

    private ResultActions submit(String token, String body) throws Exception {
        var request = post("/api/v1/enrollment/intents").contentType("application/json")
                .header("X-Trace-Id", "demo-trace").content(body);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return mvc.perform(request);
    }

    @Test
    void fixtureLauncherAcceptsAnAuthenticatedRequestOverHttp() throws Exception {
        // Pass the test key as a default property rather than a logged command-line argument.
        try (var context = FirstRoundFixtureServer.application()
                .properties("JWT_SECRET=" + KEY, "JWT_ISSUER=demo-campus", "demo.student=demo-user")
                .run("--server.port=0")) {
            var port = context.getEnvironment().getRequiredProperty("local.server.port");
            var uri = URI.create("http://127.0.0.1:" + port + "/api/v1/enrollment/intents");
            var request = HttpRequest.newBuilder(uri).header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + token(KEY, "demo-campus", STUDENT, 120))
                    .POST(HttpRequest.BodyPublishers.ofString(VALID)).build();
            var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            var body = json.readTree(response.body());
            assertEquals("SUBMITTED", body.at("/data/status").asText());
            assertEquals(response.headers().firstValue("X-Trace-Id").orElseThrow(), body.get("traceId").asText());
        }
    }

    private void error(ResultActions result, int expected, String code) throws Exception {
        result.andExpect(status().is(expected)).andExpect(jsonPath("$.code").value(code))
                .andExpect(header().string("X-Trace-Id", "demo-trace"))
                .andExpect(jsonPath("$.traceId").value("demo-trace")).andExpect(jsonPath("$.data").isEmpty());
    }

    private String token(String key, String issuer, List<String> grants, long ttl) throws Exception {
        var claims = new JWTClaimsSet.Builder().issuer(issuer).subject("demo-user")
                .expirationTime(Date.from(Instant.now().plusSeconds(ttl))).claim("authorities", grants).build();
        var signed = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        signed.sign(new MACSigner(key));
        return signed.serialize();
    }
}
