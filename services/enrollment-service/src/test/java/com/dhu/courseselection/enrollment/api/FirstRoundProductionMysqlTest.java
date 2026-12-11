package com.dhu.courseselection.enrollment.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "enrollment.first-round.enabled=true")
@EnabledIfEnvironmentVariable(named = "T13_TEST_MYSQL_URL", matches = ".+")
class FirstRoundProductionMysqlTest {
    private static final String SERVICE = UUID.randomUUID().toString();
    private static final String SIGNING_KEY = UUID.randomUUID().toString();
    private static final HttpServer CAMPUS = campus();
    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired @Qualifier("firstRoundDataSource") DataSource source;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("JWT_SECRET", () -> SIGNING_KEY);
        registry.add("JWT_ISSUER", () -> "demo-campus");
        registry.add("enrollment.first-round.jdbc-url", () -> System.getenv("T13_TEST_MYSQL_URL"));
        registry.add("enrollment.first-round.username", () -> System.getenv("T13_TEST_MYSQL_USER"));
        registry.add("enrollment.first-round.password", () -> System.getenv("T13_TEST_MYSQL_PASSWORD"));
        registry.add("enrollment.first-round.academic-base-url", () -> "http://127.0.0.1:" + CAMPUS.getAddress().getPort());
        registry.add("enrollment.first-round.academic-token", () -> SERVICE);
    }

    private static HttpServer campus() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/v1/internal/academic/enrollment/student-binding", exchange -> {
                boolean authorized = ("Bearer " + SERVICE).equals(exchange.getRequestHeaders().getFirst("Authorization"))
                        && "username=demo-user".equals(exchange.getRequestURI().getRawQuery());
                byte[] body = (authorized ? "{\"code\":\"OK\",\"data\":{\"studentId\":93001}}" : "{}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(authorized ? 200 : 401, body.length);
                try (var output = exchange.getResponseBody()) { output.write(body); }
            });
            server.start();
            return server;
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    @AfterAll
    static void stopCampus() { CAMPUS.stop(0); }

    @Test
    void submitsAndReplaysThroughProductionBeansAndMysql() throws Exception {
        long round = UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE;
        var sql = new JdbcTemplate(source);
        Instant now = Instant.now();
        sql.update("INSERT INTO fr_round(round_id,term_id,rule_version,opens_ms,closes_ms) VALUES(?,93001,5,?,?)",
                round, now.minusSeconds(60).toEpochMilli(), now.plusSeconds(300).toEpochMilli());
        String jwt = FirstRoundHttpTest.token(SIGNING_KEY, "demo-campus", List.of("ROLE_STUDENT", "enrollment:write"), 120);
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/enrollment/intents"))
                .header("Authorization", "Bearer " + jwt).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"roundId\":" + round + ",\"teachingClassId\":205}")).build();
        try (var client = HttpClient.newHttpClient()) {
            assertThat(client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(503);
            ObjectNode fixture;
            try (var input = Objects.requireNonNull(getClass().getResourceAsStream("/first-round/academic-snapshot.json"))) {
                fixture = (ObjectNode) json.readTree(input);
            }
            fixture.put("roundId", round).put("capturedAt", now.minusSeconds(120).toString());
            String payload = json.writeValueAsString(fixture);
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8)));
            sql.update("INSERT INTO fr_academic_snapshot(round_id,term_id,rule_version,payload,payload_sha256) VALUES(?,93001,5,?,?)",
                    round, payload, digest);
            var first = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(first.statusCode()).isEqualTo(200);
            assertThat(json.readTree(first.body()).at("/data/status").asText()).isEqualTo("SUBMITTED");
            var replay = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(json.readTree(replay.body()).get("data")).isEqualTo(json.readTree(first.body()).get("data"));
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM fr_intent WHERE round_id=? AND student_id=93001",
                    Integer.class, round)).isOne();
        }
    }
}
