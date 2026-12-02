package com.dhu.courseselection.enrollment.realtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

@EnabledIfEnvironmentVariable(named = "REALTIME_REDIS_SERVER", matches = ".+")
class RedisRealtimeLedgerTest {
    @TempDir static Path directory;
    static Process process;
    static LettuceConnectionFactory factory;
    static StringRedisTemplate redis;
    RedisRealtimeLedger ledger;
    String p;

    @BeforeAll
    static void start() throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                startOnce();
                return;
            } catch (org.springframework.data.redis.RedisConnectionFailureException unavailable) {
                last = unavailable;
                stop();
            }
        }
        throw new IllegalStateException("Disposable Redis failed to start: "
                + java.nio.file.Files.readString(directory.resolve("redis.log")), last);
    }

    private static void startOnce() throws Exception {
        int port;
        try (var socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        process = new ProcessBuilder(System.getenv("REALTIME_REDIS_SERVER"), "--bind", "127.0.0.1",
                "--port", Integer.toString(port), "--save", "", "--appendonly", "no")
                .directory(directory.toFile()).redirectErrorStream(true)
                .redirectOutput(directory.resolve("redis.log").toFile()).start();
        factory = new LettuceConnectionFactory("127.0.0.1", port);
        factory.afterPropertiesSet();
        redis = new StringRedisTemplate(factory);
        for (int n = 0; n < 100; n++) {
            try {
                redis.hasKey("probe");
                return;
            } catch (org.springframework.data.redis.RedisConnectionFailureException e) {
                if (!process.isAlive() || n == 99) throw e;
                Thread.sleep(50);
            }
        }
    }

    @AfterAll
    static void stop() throws Exception {
        if (factory != null) {
            factory.destroy();
            factory = null;
        }
        if (process != null) {
            process.destroy();
            if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly().waitFor();
            process = null;
        }
    }

    @BeforeEach
    void snapshot() {
        // This server belongs to the test and uses a temporary data directory.
        try (var connection = factory.getConnection()) {
            connection.serverCommands().flushDb();
        }
        String version = UUID.randomUUID().toString();
        p = "dhu:rt:v:" + version + ":";
        ledger = new RedisRealtimeLedger(redis, new ObjectMapper(), 1000);
        long now = System.currentTimeMillis();
        hash("round:1", "phase", "SECOND", "opens", "" + (now - 60000), "closes", "" + (now + 60000),
                "withdraw", "DIRECT", "waitlist", "1");
        redis.opsForSet().add(p + "classes:1", "21", "22");
        for (String id : List.of("21", "22")) {
            hash("class:" + id, "cost", "100", "tokens", "mon-1");
            hash("available", id, "1");
        }
        for (int i = 0; i < 20; i++) {
            String student = "student:" + i;
            hash("student:" + student, "used", "0", "max", "200");
            hash("allow:21", student, "RW");
            hash("allow:22", student, "RW");
        }
        redis.opsForValue().set(p + "ready", "1");
        redis.opsForValue().set("dhu:rt:active", version);
    }

    void hash(String key, String... pairs) {
        for (int i = 0; i < pairs.length; i += 2) redis.opsForHash().put(p + key, pairs[i], pairs[i+1]);
    }

    @Test
    void lastSeatAndRecoverableOutbox() throws Exception {
        List<Callable<Reservation>> calls = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            String student = "student:" + i;
            calls.add(() -> {
                try {
                    return ledger.reserve(student, "REGISTER", 1, "21", "same-key");
                } catch (RealtimeException e) {
                    assertThat(e.code()).isEqualTo("FULL");
                    return null;
                }
            });
        }
        try (var pool = Executors.newFixedThreadPool(10)) {
            int winners = 0;
            for (var result : pool.invokeAll(calls)) if (result.get() != null) winners++;
            assertThat(winners).isOne();
        }
        var event = ledger.pending(10).getFirst();
        assertThat(ledger.pending(10)).containsExactly(event);
        assertThat(ledger.reserve(event.student(), "REGISTER", 1, "21", "same-key")).isEqualTo(event);
        assertThatThrownBy(() -> ledger.reserve(event.student(), "REGISTER", 1, "22", "same-key"))
                .isInstanceOfSatisfying(RealtimeException.class, e -> assertThat(e.code()).isEqualTo("CONFLICT"));
        ledger.confirmed(event);
        ledger.published(event); // consumer can beat publisher acknowledgement
        ledger.confirmed(event);
        assertThat(ledger.pending(10)).isEmpty();
        assertThat(ledger.find(event.student(), event.requestId()).status()).isEqualTo("CONFIRMED");
        assertThat(ledger.idleAvailability(1, 21)).isZero();
    }

    @Test
    void crossClassAndOwnerChecksAndDirectWithdrawal() {
        var registration = ledger.reserve("student:1", "REGISTER", 1, "21", "a");
        fails("INELIGIBLE", () -> ledger.reserve("student:1", "REGISTER", 1, "22", "b"));
        ledger.confirmed(registration);
        fails("FORBIDDEN", () -> ledger.reserve("student:2", "WITHDRAW", 1, registration.enrollmentId(), "c"));
        var withdraw = ledger.reserve("student:1", "WITHDRAW", 1, registration.enrollmentId(), "d");
        fails("CONFLICT", () -> ledger.reserve("student:1", "WITHDRAW", 1, registration.enrollmentId(), "e"));
        fails("FULL", () -> ledger.reserve("student:2", "REGISTER", 1, "21", "f"));
        ledger.confirmed(withdraw);
        ledger.confirmed(withdraw);
        assertThat(ledger.idleAvailability(1, 21)).isOne();
        assertThat(ledger.reserve("student:1", "REGISTER", 1, "22", "g").status()).isEqualTo("PENDING");
    }

    @Test
    void holdsWaitForDatabaseReleaseAndWaitlistHasNoSeat() throws Exception {
        hash("round:1", "phase", "ADJUST", "withdraw", "HOLD");
        var registration = ledger.reserve("student:1", "REGISTER", 1, "21", "a");
        ledger.confirmed(registration);
        var wait = ledger.reserve("student:2", "WAITLIST", 1, "21", "b");
        ledger.confirmed(wait);
        var cancel = ledger.reserve("student:2", "CANCEL_WAITLIST", 1, "21", "c");
        assertThat(cancel.enrollmentId()).isEqualTo(wait.requestId());
        ledger.confirmed(cancel);
        long due = System.currentTimeMillis() + 1000;
        redis.opsForZSet().add(p + "releases:1", Long.toString(due), due);
        var withdraw = ledger.reserve("student:1", "WITHDRAW", 1, registration.enrollmentId(), "d");
        assertThat(withdraw.releaseAt()).isEqualTo(due);
        ledger.confirmed(withdraw);
        fails("UNAVAILABLE", () -> ledger.releaseCommitted(withdraw));
        Thread.sleep(Math.max(0, due - System.currentTimeMillis()) + 30);
        fails("FULL", () -> ledger.reserve("student:3", "REGISTER", 1, "21", "e"));
        ledger.releaseCommitted(withdraw);
        ledger.releaseCommitted(withdraw);
        assertThat(ledger.idleAvailability(1, 21)).isOne();
    }

    @Test
    void failClosedAndIdempotentRateLimiting() {
        hash("round:1", "rateLimit", "1");
        var first = ledger.reserve("student:1", "REGISTER", 1, "21", "key");
        assertThat(ledger.reserve("student:1", "REGISTER", 1, "21", "key")).isEqualTo(first);
        fails("RATE_LIMITED", () -> ledger.reserve("student:1", "REGISTER", 1, "22", "another"));
        fails("FORBIDDEN", () -> ledger.find("student:2", first.requestId()));
        hash("round:1", "withdraw", "HOLD");
        fails("UNAVAILABLE", () -> ledger.reserve("student:3", "REGISTER", 1, "22", "key"));
        hash("round:1", "withdraw", "DIRECT", "closes", "1", "opens", "0");
        fails("ROUND_CLOSED", () -> ledger.reserve("student:3", "REGISTER", 1, "22", "key"));
        redis.delete(p + "ready");
        fails("UNAVAILABLE", () -> ledger.reserve("student:4", "REGISTER", 1, "22", "key"));
        fails("UNAVAILABLE", () -> ledger.waiting("student:4", 1, 22));
    }

    @Test
    void differentIdempotencyKeysCannotDefeatConcurrentWithdrawalOrCrossClassRule() throws Exception {
        try (var pool = Executors.newFixedThreadPool(10)) {
            var start = new java.util.concurrent.CountDownLatch(1);
            List<java.util.concurrent.Future<Reservation>> selections = new ArrayList<>();
            for (String id : List.of("21", "22")) {
                selections.add(pool.submit(() -> {
                    start.await();
                    try {
                        return ledger.reserve("student:1", "REGISTER", 1, id, id);
                    } catch (RealtimeException rejected) {
                        assertThat(rejected.code()).isEqualTo("INELIGIBLE");
                        return null;
                    }
                }));
            }
            start.countDown();
            List<Reservation> won = new ArrayList<>();
            for (var future : selections) {
                var result = future.get();
                if (result != null) won.add(result);
            }
            assertThat(won).hasSize(1);
            Reservation registered = won.getFirst();
            ledger.confirmed(registered);
            List<Callable<Reservation>> withdrawals = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                String key = "withdraw-" + i;
                withdrawals.add(() -> {
                    try {
                        return ledger.reserve("student:1", "WITHDRAW", 1, registered.enrollmentId(), key);
                    } catch (RealtimeException rejected) {
                        assertThat(rejected.code()).isEqualTo("CONFLICT");
                        return null;
                    }
                });
            }
            List<Reservation> accepted = new ArrayList<>();
            for (var future : pool.invokeAll(withdrawals)) {
                var result = future.get();
                if (result != null) accepted.add(result);
            }
            assertThat(accepted).hasSize(1);
            ledger.confirmed(accepted.getFirst());
            assertThat(ledger.idleAvailability(1, registered.teachingClassId())).isOne();
        }
    }

    @Test
    void creditLimitAndWaitlistLifecycle() {
        hash("student:student:1", "max", "99");
        fails("INELIGIBLE", () -> ledger.reserve("student:1", "REGISTER", 1, "21", "a"));
        hash("available", "21", "0");
        var join = ledger.reserve("student:2", "WAITLIST", 1, "21", "b");
        assertThat(ledger.waiting("student:2", 1, 21)).isFalse();
        fails("CONFLICT", () -> ledger.reserve("student:2", "WAITLIST", 1, "21", "c"));
        ledger.published(join);
        assertThat(ledger.find("student:2", join.requestId()).status()).isEqualTo("ACCEPTED");
        ledger.confirmed(join);
        assertThat(ledger.waiting("student:2", 1, 21)).isTrue();
        var cancel = ledger.reserve("student:2", "CANCEL_WAITLIST", 1, "21", "d");
        ledger.confirmed(cancel);
        assertThat(ledger.waiting("student:2", 1, 21)).isFalse();
        assertThat(ledger.idleAvailability(1, 21)).isZero();
    }

    @Test
    void publishUsesGenerationFenceAndDrainedState() {
        var publish = new org.springframework.data.redis.core.script.DefaultRedisScript<String>();
        publish.setLocation(new org.springframework.core.io.ClassPathResource("realtime/publish-snapshot.lua"));
        publish.setResultType(String.class);
        String old = redis.opsForValue().get("dhu:rt:active");
        String next = "newversion";
        String n = "dhu:rt:v:" + next + ":";
        redis.opsForHash().putAll(n + "manifest", java.util.Map.of("term", "synthetic", "cutoff", "123",
                "sourceSha256", "0".repeat(64)));
        redis.opsForValue().set(n + "ready", "1");
        assertThat(redis.execute(publish, List.of(), "stale", next)).isEqualTo("STALE_VERSION");
        assertThat(redis.execute(publish, List.of(), old, next)).isEqualTo("NOT_PAUSED");
        var reg = ledger.reserve("student:1", "REGISTER", 1, "21", "a");
        redis.opsForValue().set("dhu:rt:admissions-paused", "1");
        assertThat(redis.execute(publish, List.of(), old, next)).isEqualTo("BUSY");
        fails("UNAVAILABLE", () -> ledger.reserve("student:2", "REGISTER", 1, "22", "a"));
        ledger.confirmed(reg);
        assertThat(redis.execute(publish, List.of(), old, next)).isEqualTo("NOT_VERIFIED");
        assertThat(validateCutover(old, next)).isEqualTo("MISMATCH");

        // Restage a fresh sealed candidate from the now-drained authoritative source.
        String good = "completeversion";
        String g = "dhu:rt:v:" + good + ":";
        redis.opsForHash().putAll(g + "manifest", redis.opsForHash().entries(n + "manifest"));
        for (int i = 0; i < 20; i++) {
            String suffix = "student:student:" + i;
            redis.opsForHash().putAll(g + suffix, redis.opsForHash().entries(p + suffix));
        }
        for (String suffix : List.of("active:student:1", "occupied:student:1", "enrollment:" + reg.enrollmentId())) {
            redis.opsForHash().putAll(g + suffix, redis.opsForHash().entries(p + suffix));
        }
        redis.opsForValue().set(g + "ready", "1");
        assertThat(validateCutover(old, good)).isEqualTo("VERIFIED");
        assertThat(redis.execute(publish, List.of(), old, good)).isEqualTo("OK");
        assertThat(redis.execute(publish, List.of(), old, next)).isEqualTo("STALE_VERSION");
        assertThat(ledger.reserve("student:1", "REGISTER", 1, "21", "a").status()).isEqualTo("CONFIRMED");
    }

    String validateCutover(String old, String next) {
        var check = new org.springframework.data.redis.core.script.DefaultRedisScript<String>();
        check.setLocation(new org.springframework.core.io.ClassPathResource("realtime/validate-cutover.lua"));
        check.setResultType(String.class);
        for (int i = 0; i < 1000; i++) {
            String result = redis.execute(check, List.of(), old, next);
            if (!"MORE".equals(result)) return result;
        }
        throw new AssertionError("Small fixture did not finish comparison");
    }

    @Test
    void guardedRepairChecksObservedCounterGenerationAndPendingWork() {
        assertThat(ledger.repairIdleAvailability(1, 21, 1, 2)).isFalse();
        var reg = ledger.reserve("student:1", "REGISTER", 1, "21", "key");
        redis.opsForValue().set("dhu:rt:admissions-paused", "1");
        redis.opsForValue().set("dhu:rt:repair-generation", redis.opsForValue().get("dhu:rt:active"));
        assertThat(ledger.repairIdleAvailability(1, 21, 0, 2)).isFalse();
        ledger.confirmed(reg);
        assertThat(ledger.repairIdleAvailability(1, 21, 1, 2)).isFalse();
        assertThat(ledger.repairIdleAvailability(1, 21, 0, 2)).isTrue();
        assertThat(ledger.idleAvailability(1, 21)).isEqualTo(2);
        redis.opsForHash().delete(p + "available", "21");
        assertThat(ledger.repairIdleAvailability(1, 21, 0, 2)).isFalse();
    }

    static void fails(String code, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(RealtimeException.class,
                e -> assertThat(e.code()).isEqualTo(code));
    }
}
