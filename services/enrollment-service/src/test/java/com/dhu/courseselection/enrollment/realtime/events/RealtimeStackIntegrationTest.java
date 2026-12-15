package com.dhu.courseselection.enrollment.realtime.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.dhu.courseselection.enrollment.realtime.RealtimeLedger;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.zaxxer.hikari.HikariDataSource;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "enrollment.realtime.enabled=true", "enrollment.realtime.concurrency=1",
        "enrollment.realtime.retry-ms=3600000", "enrollment.realtime.reconcile-ms=3600000"})
@EnabledIfEnvironmentVariable(named = "T16_STACK_REDIS_PORT", matches = "[0-9]+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RealtimeStackIntegrationTest {
    static final String VERSION = "stack-" + UUID.randomUUID();
    static final String PREFIX = "dhu:rt:v:" + VERSION + ":";
    static final String SIGNING_KEY = UUID.randomUUID().toString();
    static final String TOPIC = "enrollment." + VERSION;
    final HttpClient http = HttpClient.newHttpClient();
    @LocalServerPort int port;
    @Autowired ObjectMapper mapper;
    @Autowired StringRedisTemplate redis;
    @Autowired HikariDataSource source;
    @Autowired RealtimeDelivery delivery;
    @Autowired RealtimeLedger ledger;
    @Autowired DeliveryStore store;
    JdbcTemplate sql;

    @DynamicPropertySource
    static void externalServices(DynamicPropertyRegistry p) throws Exception {
        var broker = System.getenv("T16_TEST_BROKER");
        try (var admin = Admin.create(Map.of("bootstrap.servers", broker))) {
            admin.createTopics(List.of(new NewTopic(TOPIC, 1, (short) 1), new NewTopic(TOPIC + ".DLT", 1, (short) 1)))
                    .all().get(20, TimeUnit.SECONDS);
        }
        // Both records predate the first assignment of these fresh writer and repair groups.
        try (var producer = new KafkaProducer<String,String>(Map.of("bootstrap.servers", broker),
                new StringSerializer(), new StringSerializer())) {
            for (String topic : List.of(TOPIC, TOPIC + ".DLT")) {
                producer.send(new ProducerRecord<>(topic, "synthetic-invalid", "{}")).get(10, TimeUnit.SECONDS);
            }
        }
        p.add("spring.kafka.bootstrap-servers", () -> broker);
        p.add("spring.data.redis.host", () -> "127.0.0.1");
        p.add("spring.data.redis.port", () -> System.getenv("T16_STACK_REDIS_PORT"));
        p.add("enrollment.realtime.topic", () -> TOPIC);
        p.add("enrollment.realtime.group", () -> TOPIC + ".writers");
        p.add("enrollment.realtime.jdbc-url", () -> System.getenv("T16_TEST_MYSQL_URL"));
        p.add("enrollment.realtime.username", () -> System.getenv("T16_TEST_MYSQL_USER"));
        p.add("enrollment.realtime.password", () -> System.getenv("T16_TEST_MYSQL_PASSWORD"));
        p.add("JWT_ISSUER", () -> "stack-test");
        p.add("JWT_SECRET", () -> SIGNING_KEY);
    }

    @BeforeAll
    void prepareDisposableStores() {
        sql = new JdbcTemplate(source);
        assertThat(number("SELECT COUNT(*) FROM rt_class")).as("Fresh test schema").isZero();
        assertThat(redis.opsForValue().setIfAbsent("dhu:rt:active", VERSION)).as("Fresh test Redis").isTrue();
        redis.opsForValue().set(PREFIX + "ready", "1");
        for (String student : List.of("stack-a", "stack-b")) {
            sql.update("INSERT INTO rt_student(student_id,max_credits,used_credits) VALUES (?,20,0)", student);
            redis.opsForHash().putAll(PREFIX + "student:" + student, Map.of("max", "20", "used", "0"));
        }
    }

    void addClass(int id, String phase, String mode) {
        long now = System.currentTimeMillis();
        redis.opsForHash().putAll(PREFIX + "round:" + id, Map.of("phase", phase, "withdraw", mode, "waitlist", "1",
                "opens", Long.toString(now - 60000), "closes", Long.toString(now + 600000)));
        redis.opsForSet().add(PREFIX + "classes:" + id, Integer.toString(id));
        redis.opsForHash().putAll(PREFIX + "class:" + id, Map.of("cost", "0", "tokens", ""));
        redis.opsForHash().putAll(PREFIX + "allow:" + id, Map.of("stack-a", "RW", "stack-b", "RW"));
        redis.opsForHash().put(PREFIX + "available", Integer.toString(id), "1");
        sql.update("INSERT INTO rt_class(class_id,round_id,capacity,occupied) VALUES (?,?,1,0)", id, id);
        for (String student : List.of("stack-a", "stack-b")) grant(student, id);
    }

    void grant(String student, int id) {
        sql.update("INSERT INTO rt_permission(student_id,class_id,can_register,can_withdraw) VALUES (?,?,TRUE,TRUE)", student, id);
    }

    int number(String query, Object... args) {
        return sql.queryForObject(query, Integer.class, args);
    }

    JsonNode request(String path, String student, Map<String,Object> body, String key, int expected) throws Exception {
        var claims = new JWTClaimsSet.Builder().issuer("stack-test").subject(student)
                .expirationTime(new Date(System.currentTimeMillis() + 60000))
                .claim("authorities", List.of("ROLE_STUDENT", "enrollment:read", "enrollment:write")).build();
        var token = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        token.sign(new MACSigner(SIGNING_KEY));
        var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/enrollment/" + path))
                .timeout(Duration.ofSeconds(12)).header("Authorization", "Bearer " + token.serialize());
        if (body != null) req.header("Content-Type", "application/json").header("Idempotency-Key", key)
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        var response = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(path).isEqualTo(expected);
        return mapper.readTree(response.body());
    }

    Map<String,Object> target(int id) { return Map.of("roundId", id, "teachingClassId", id); }

    String submit(String path, String student, Map<String,Object> body, String key) throws Exception {
        return request(path, student, body, key, 202).required("data").required("requestId").textValue();
    }

    void confirmed(String student, String id) {
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(request("requests/" + id, student, null, null, 200).at("/data/status").asText()).isEqualTo("CONFIRMED");
            assertThat(number("SELECT COUNT(*) FROM rt_event WHERE event_id=? AND redis_synced=TRUE AND rejected=FALSE", id)).isOne();
        });
    }

    void capacity(int id, int occupied, int active, String available) {
        assertThat(number("SELECT occupied FROM rt_class WHERE class_id=?", id)).isEqualTo(occupied);
        assertThat(number("SELECT COUNT(*) FROM rt_enrollment WHERE class_id=? AND active=TRUE", id)).isEqualTo(active);
        assertThat(redis.opsForHash().get(PREFIX + "available", Integer.toString(id))).isEqualTo(available);
    }

    @Test
    void committedPipelineIsReplaySafeAndDoesNotDoubleChargeCapacity() {
        addClass(25, "SECOND", "DIRECT");
        addClass(26, "SECOND", "DIRECT");
        var reservations = List.of(
                ledger.reserve("stack-a", "REGISTER", 25, "25", "batch-25"),
                ledger.reserve("stack-b", "REGISTER", 26, "26", "batch-26"));
        reservations.forEach(ledger::published);
        var decisions = store.applyBatch(reservations.stream().map(RealtimeEvent::from).toList());
        assertThat(decisions).noneMatch(DeliveryStore.Decision::rejected);
        var replay = RealtimeEvent.from(reservations.getFirst());
        assertThat(store.applyBatch(List.of(replay, replay, RealtimeEvent.from(reservations.getLast()))))
                .containsExactly(decisions.getFirst(), decisions.getFirst(), decisions.getLast());
        assertThat(ledger.confirmBatch(reservations)).isTrue();
        assertThat(ledger.confirmBatch(reservations)).isTrue();
        store.syncDoneBatch(reservations.stream().map(r -> r.requestId()).toList());
        for (var r : reservations) {
            assertThat(number("SELECT COUNT(*) FROM rt_event WHERE event_id=? AND redis_synced=TRUE", r.requestId())).isOne();
            assertThat(ledger.find(r.student(), r.requestId()).status()).isEqualTo("CONFIRMED");
            capacity((int) r.teachingClassId(), 1, 1, "0");
        }
        var drops = reservations.stream().map(r -> ledger.reserve(r.student(),"WITHDRAW",r.roundId(),
                r.enrollmentId(),"drop-" + r.roundId())).toList();
        drops.forEach(ledger::published);
        var withdrawals = drops.stream().map(RealtimeEvent::from).toList();
        var applied = store.applyBatch(withdrawals);
        assertThat(applied).noneMatch(DeliveryStore.Decision::rejected);
        assertThat(store.applyBatch(withdrawals)).isEqualTo(applied);
        assertThat(ledger.confirmBatch(drops)).isTrue();
        store.syncDoneBatch(drops.stream().map(r -> r.requestId()).toList());
        for (var drop : drops) capacity((int) drop.teachingClassId(),0,0,"1");
    }

    @Test
    void secondRoundDirectReleaseAndWaitlistLifecycle() throws Exception {
        int id = 21;
        addClass(id, "SECOND", "DIRECT");
        var enrollment = submit("registrations", "stack-a", target(id), "register-21");
        confirmed("stack-a", enrollment);
        assertThat(submit("registrations", "stack-a", target(id), "register-21")).isEqualTo(enrollment);
        assertThat(request("registrations", "stack-b", target(id), "full-21", 409).path("code").asText())
                .isEqualTo("ENROLLMENT_FULL");
        confirmed("stack-b", submit("waitlist", "stack-b", target(id), "join-21"));
        assertThat(number("SELECT COUNT(*) FROM rt_waitlist WHERE class_id=?", id)).isOne();
        assertThat(request("waitlist/21/21", "stack-b", null, null, 200).at("/data/waiting").asBoolean()).isTrue();
        confirmed("stack-b", submit("waitlist/cancellations", "stack-b", target(id), "cancel-21"));
        assertThat(number("SELECT COUNT(*) FROM rt_waitlist WHERE class_id=?", id)).isZero();
        capacity(id, 1, 1, "0");
        confirmed("stack-a", submit("withdrawals", "stack-a", Map.of("roundId", id, "enrollmentId", enrollment), "withdraw-21"));
        capacity(id, 0, 0, "1");
        assertThat(number("SELECT COUNT(*) FROM rt_release WHERE class_id=?", id)).isZero();
        confirmed("stack-b", submit("registrations", "stack-b", target(id), "take-21"));
        capacity(id, 1, 1, "0");
    }

    @Test
    void adjustmentHoldsSeatUntilPublishedReleaseTime() throws Exception {
        int id = 22;
        addClass(id, "ADJUST", "HOLD");
        var enrollment = submit("registrations", "stack-a", target(id), "register-22");
        confirmed("stack-a", enrollment);
        long due = System.currentTimeMillis() + 8000;
        redis.opsForZSet().add(PREFIX + "releases:" + id, Long.toString(due), due);
        confirmed("stack-a", submit("withdrawals", "stack-a", Map.of("roundId", id, "enrollmentId", enrollment), "withdraw-22"));
        delivery.reconcileCommitted();
        assertThat(System.currentTimeMillis()).as("Observed before release").isLessThan(due);
        capacity(id, 1, 0, "0");
        assertThat(number("SELECT COUNT(*) FROM rt_release WHERE class_id=? AND due_at=? AND sql_released=FALSE", id, due)).isOne();
        assertThat(request("registrations", "stack-b", target(id), "early-22", 409).path("code").asText()).isEqualTo("ENROLLMENT_FULL");
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            delivery.reconcileCommitted();
            capacity(id, 0, 0, "1");
            assertThat(number("SELECT COUNT(*) FROM rt_release WHERE class_id=? AND redis_released=TRUE", id)).isOne();
        });
        confirmed("stack-b", submit("registrations", "stack-b", target(id), "take-22"));
        capacity(id, 1, 1, "0");
    }

    @Test
    void freshGroupsReadExistingMainAndDeadLetterRecords() {
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(number("SELECT COUNT(*) FROM rt_repair WHERE reason='INVALID_EVENT' AND detail LIKE ?",
                        TOPIC + ".DLT:%")).isEqualTo(2));
    }

    @Test
    void rejectedZeroCreditRegistrationReturnsTheSeat() throws Exception {
        int id = 24;
        addClass(id, "SECOND", "DIRECT");
        sql.update("UPDATE rt_permission SET can_register=FALSE WHERE student_id='stack-a' AND class_id=?", id);
        var rejected = submit("registrations", "stack-a", target(id), "deny-24");
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(request("requests/" + rejected, "stack-a", null, null, 200).at("/data/status").asText()).isEqualTo("REJECTED");
            assertThat(number("SELECT COUNT(*) FROM rt_event WHERE event_id=? AND redis_synced=TRUE AND rejected=TRUE",
                    rejected)).isOne();
        });
        capacity(id, 0, 0, "1");
        confirmed("stack-b", submit("registrations", "stack-b", target(id), "take-24"));
        capacity(id, 1, 1, "0");
    }

    @Test
    void deadLetterRedriveAndFencedCapacityReconciliation() throws Exception {
        int id = 23;
        addClass(id, "SECOND", "DIRECT");
        sql.update("DELETE FROM rt_permission WHERE class_id=? AND student_id='stack-a'", id);
        String event = submit("registrations", "stack-a", target(id), "register-23");
        await().atMost(Duration.ofSeconds(35)).untilAsserted(() -> {
            assertThat(request("requests/" + event, "stack-a", null, null, 200).at("/data/status").asText()).isEqualTo("NEED_RECONCILE");
            assertThat(number("SELECT COUNT(*) FROM rt_repair WHERE event_id=? AND reason='DELIVERY' AND detail LIKE ? AND resolved=FALSE",
                    event, TOPIC + ".DLT:%")).isOne();
        });
        capacity(id, 0, 0, "0");
        grant("stack-a", id);
        delivery.repair();
        delivery.reconcileCommitted();
        confirmed("stack-a", event);
        capacity(id, 1, 1, "0");
        assertThat(number("SELECT COUNT(*) FROM rt_repair WHERE event_id=? AND resolved=TRUE", event)).isOne();
        redis.opsForHash().put(PREFIX + "available", "23", "1");
        delivery.repair();
        assertThat(number("SELECT COUNT(*) FROM rt_repair WHERE repair_key='class:23' AND reason='CAPACITY_DRIFT' AND resolved=FALSE")).isOne();
        redis.opsForValue().set("dhu:rt:admissions-paused", "1");
        redis.opsForValue().set("dhu:rt:repair-generation", VERSION);
        try {
            delivery.repair();
            capacity(id, 1, 1, "0");
            assertThat(number("SELECT COUNT(*) FROM rt_repair WHERE repair_key='class:23' AND resolved=TRUE")).isOne();
        } finally {
            redis.delete(List.of("dhu:rt:admissions-paused", "dhu:rt:repair-generation"));
        }
    }
}
