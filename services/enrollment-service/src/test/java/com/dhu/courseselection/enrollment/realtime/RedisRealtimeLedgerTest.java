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
        Path log = directory.resolve("redis.log");
        throw new IllegalStateException("Disposable Redis failed to start: "
                + (java.nio.file.Files.exists(log) ? java.nio.file.Files.readString(log) : "see standard error"), last);
    }

    private static void startOnce() throws Exception {
        int port;
        try (var socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        process = new ProcessBuilder(System.getenv("REALTIME_REDIS_SERVER"), "--bind", "127.0.0.1",
                "--port", Integer.toString(port), "--save", "", "--appendonly", "no", "--logfile", "redis.log")
                .directory(directory.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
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
        hash("manifest", "term", "synthetic", "cutoff", "123", "sourceSha256", "0".repeat(64), "initialEntries", "93");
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
        String old = redis.opsForValue().get("dhu:rt:active");
        String next = "complete";
        assertThat(publish("stale", next)).isEqualTo("STALE_VERSION");
        assertThat(publish(old, next)).isEqualTo("NOT_PAUSED");
        var reg = ledger.reserve("student:1", "REGISTER", 1, "21", "before-cutover");
        ledger.confirmed(reg);
        var wait = ledger.reserve("student:2", "WAITLIST", 1, "21", "join-before");
        stageFixture("busy");
        seal("busy");
        redis.opsForValue().set("dhu:rt:admissions-paused", "1");
        assertThat(publish(old, "busy")).isEqualTo("BUSY");
        fails("UNAVAILABLE", () -> ledger.reserve("student:3", "REGISTER", 1, "22", "paused"));
        ledger.confirmed(wait);
        stageFixture(next);
        String staged = "dhu:rt:v:" + next + ":";
        for (String suffix : List.of("active:student:1", "occupied:student:1",
                "enrollment:" + reg.enrollmentId(), "wait:1:student:2")) {
            redis.copy(p + suffix, staged + suffix, false);
        }
        seal(next);
        assertThat(publish(old, next)).isEqualTo("NOT_VERIFIED");
        assertThat(validateCutover(old, next)).isEqualTo("VERIFIED");
        assertThat(publish(old, next)).isEqualTo("OK");
        assertThat(publish(old, "other")).isEqualTo("STALE_VERSION");

        assertThat(ledger.idleAvailability(1, 21)).isZero();
        fails("FULL", () -> ledger.reserve("student:3", "REGISTER", 1, "21", "full-after"));
        fails("INELIGIBLE", () -> ledger.reserve("student:1", "REGISTER", 1, "22", "conflict-after"));
        assertThat(ledger.waiting("student:2", 1, 21)).isTrue();
        ledger.confirmed(ledger.reserve("student:2", "CANCEL_WAITLIST", 1, "21", "cancel-after"));
        ledger.confirmed(ledger.reserve("student:1", "WITHDRAW", 1, reg.enrollmentId(), "withdraw-after"));
        assertThat(ledger.idleAvailability(1, 21)).isOne();
        ledger.confirmed(ledger.reserve("student:3", "REGISTER", 1, "21", "register-after"));
        assertThat(ledger.idleAvailability(1, 21)).isZero();
        assertThat(redis.opsForHash().get(p + "active:student:1", "21")).isEqualTo(reg.enrollmentId());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "missing-balance", "invented-balance", "missing-rule", "missing-round", "missing-class-member",
            "missing-grant", "invented-grant", "wrong-type", "extra-student", "extra-active", "extra-occupied",
            "extra-wait", "extra-enrollment", "wrong-release", "wrong-limit", "staged-lock"})
    void rejectsIncompleteOrInventedSnapshot(String defect) {
        String next = "broken";
        String staged = "dhu:rt:v:" + next + ":";
        String old = redis.opsForValue().get("dhu:rt:active");
        redis.opsForZSet().add(p + "releases:1", "100", 100);
        stageFixture(next);
        redis.copy(p + "releases:1", staged + "releases:1", false);
        switch (defect) {
            case "missing-balance" -> redis.opsForHash().delete(staged + "available", "21");
            case "invented-balance" -> redis.opsForHash().put(staged + "available", "21", "99");
            case "missing-rule" -> redis.delete(staged + "class:22");
            case "missing-round" -> redis.delete(staged + "round:1");
            case "missing-class-member" -> redis.opsForSet().remove(staged + "classes:1", "21");
            case "missing-grant" -> redis.delete(staged + "allow:22");
            case "invented-grant" -> redis.opsForHash().put(staged + "allow:22", "phantom", "RW");
            case "wrong-type" -> redis.opsForValue().set(staged + "allow:21", "RW");
            case "extra-student" -> redis.opsForHash().putAll(staged + "student:phantom",
                    java.util.Map.of("used", "0", "max", "100"));
            case "extra-active" -> redis.opsForHash().put(staged + "active:student:1", "21", "ghost");
            case "extra-occupied" -> redis.opsForHash().put(staged + "occupied:student:2", "mon-1", "ghost");
            case "extra-wait" -> redis.opsForHash().put(staged + "wait:1:student:3", "21", "ghost");
            case "extra-enrollment" -> redis.opsForHash().putAll(staged + "enrollment:ghost",
                    java.util.Map.of("student", "student:1", "class", "21"));
            case "wrong-release" -> redis.opsForZSet().add(staged + "releases:1", "100", 200);
            case "wrong-limit" -> redis.opsForHash().put(staged + "student:student:1", "max", "999");
            case "staged-lock" -> redis.opsForHash().put(staged + "withdraw-lock", "ghost", "ghost");
            default -> throw new AssertionError(defect);
        }
        seal(next);
        redis.opsForValue().set("dhu:rt:admissions-paused", "1");
        assertThat(validateCutover(old, next)).isEqualTo("MISMATCH");
        assertThat(publish(old, next)).isEqualTo("NOT_VERIFIED");
        assertThat(redis.opsForValue().get("dhu:rt:active")).isEqualTo(old);
    }

    @Test
    void firstPublishRequiresValidatedUsableSnapshot() {
        redis.delete("dhu:rt:active");
        String next = "initial";
        String staged = "dhu:rt:v:" + next + ":";
        redis.copy(p + "manifest", staged + "manifest", false);
        seal(next);
        assertThat(publish("", next)).isEqualTo("NOT_VERIFIED");
        assertThat(validateCutover("", next)).isEqualTo("MISMATCH");
        String good = "initialcomplete";
        stageFixture(good);
        seal(good);
        assertThat(validateCutover("", good)).isEqualTo("VERIFIED");
        assertThat(publish("", good)).isEqualTo("OK");
        ledger.confirmed(ledger.reserve("student:1", "REGISTER", 1, "21", "initial-request"));
        assertThat(ledger.idleAvailability(1, 21)).isZero();
    }

    @Test
    void roundDirectoryOnlyReadsPublishedRoundsForTheRequestedTermAndClass() {
        fails("UNAVAILABLE", () -> ledger.rounds("synthetic", null));
        assertThat(ledger.rounds("other-term", null)).isEmpty();

        redis.delete("dhu:rt:active");
        String next = "round-directory-fixture";
        String staged = "dhu:rt:v:" + next + ":";
        stageFixture(next);
        long exactRoundId = 9007199254740993L;
        assertThat(redis.copy(staged + "round:1", staged + "round:" + exactRoundId, false)).isTrue();
        redis.opsForSet().add(staged + "classes:" + exactRoundId, "22");
        redis.opsForHash().put(staged + "manifest", "initialEntries", "99");
        seal(next);
        assertThat(validateCutover("", next)).isEqualTo("VERIFIED");
        fails("UNAVAILABLE", () -> ledger.rounds("synthetic", null));
        assertThat(publish("", next)).isEqualTo("OK");

        assertThat(ledger.rounds("synthetic", 22L)).extracting(RealtimeLedger.RoundWindow::id)
                .containsExactly(1L, exactRoundId);
        assertThat(ledger.rounds("synthetic", 21L)).extracting(RealtimeLedger.RoundWindow::id).containsExactly(1L);
        assertThat(ledger.rounds("synthetic", 23L)).isEmpty();
    }

    @Test
    void firstSnapshotChecksSourceInventoryAndRoundConfiguration() {
        redis.delete("dhu:rt:active");
        stageFixture("partial");
        redis.delete("dhu:rt:v:partial:allow:22");
        seal("partial");
        assertThat(validateCutover("", "partial")).isEqualTo("MISMATCH");

        stageFixture("invalid");
        redis.opsForHash().put("dhu:rt:v:invalid:round:1", "withdraw", "HOLD");
        seal("invalid");
        assertThat(validateCutover("", "invalid")).isEqualTo("MISMATCH");
        assertThat(redis.hasKey("dhu:rt:active")).isFalse();
    }

    @Test
    void verifiedSnapshotCannotPublishAfterBalanceRepair() {
        String old = redis.opsForValue().get("dhu:rt:active");
        stageFixture("rebuilt");
        seal("rebuilt");
        redis.opsForValue().set("dhu:rt:admissions-paused", "1");
        assertThat(validateCutover(old, "rebuilt")).isEqualTo("VERIFIED");
        redis.opsForValue().set("dhu:rt:repair-generation", old);
        assertThat(ledger.repairIdleAvailability(1, 21, 1, 2)).isTrue();
        assertThat(publish(old, "rebuilt")).isEqualTo("NOT_VERIFIED");
        assertThat(validateCutover(old, "rebuilt")).isEqualTo("MISMATCH");
    }

    @Test
    void legacyVerifiedProofMustRebuildTheRoundDirectoryBeforePublish() {
        String old = redis.opsForValue().get("dhu:rt:active");
        String next = "legacy-verified";
        String staged = "dhu:rt:v:" + next + ":";
        stageFixture(next);
        seal(next);
        redis.opsForValue().set("dhu:rt:admissions-paused", "1");
        redis.opsForHash().putAll(staged + "cutover", java.util.Map.of(
                "format", "2", "source", old, "revision", "0", "status", "VERIFIED"));

        assertThat(publish(old, next)).isEqualTo("NOT_VERIFIED");
        assertThat(redis.hasKey(staged + "round-directory")).isFalse();
        assertThat(validateCutover(old, next)).isEqualTo("VERIFIED");
        assertThat(redis.opsForSet().isMember(staged + "round-directory", "1")).isTrue();
        assertThat(publish(old, next)).isEqualTo("OK");
    }

    void stageFixture(String version) {
        String target = "dhu:rt:v:" + version + ":";
        for (String suffix : List.of("manifest", "round:1", "classes:1", "class:21", "class:22",
                "available", "allow:21", "allow:22")) {
            assertThat(redis.copy(p + suffix, target + suffix, false)).isTrue();
        }
        for (int i = 0; i < 20; i++) {
            String suffix = "student:student:" + i;
            assertThat(redis.copy(p + suffix, target + suffix, false)).isTrue();
        }
    }

    void seal(String version) {
        redis.opsForValue().set("dhu:rt:v:" + version + ":ready", "1");
    }

    String publish(String old, String next) {
        var publish = new org.springframework.data.redis.core.script.DefaultRedisScript<String>();
        publish.setLocation(new org.springframework.core.io.ClassPathResource("realtime/publish-snapshot.lua"));
        publish.setResultType(String.class);
        return redis.execute(publish, List.of(), old, next);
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

    @org.junit.jupiter.api.Nested
    class Compensation {
        final String student = "student:1";

        @Test
        void anUnrelatedSqlEnvelopeWithTheSameIdCannotRejectOrAcknowledgeCompensation() throws Exception {
            var event = ledger.reserve(student, "REGISTER", 1, "21", "a");
            var json = new ObjectMapper();
            var changes = java.util.Map.of("student", "student:2", "operation", "WITHDRAW", "roundId", "2",
                    "target", "22", "teachingClassId", "22", "enrollmentId", "another-enrollment", "releaseAt", "1");
            for (var change : changes.entrySet()) {
                com.fasterxml.jackson.databind.node.ObjectNode fields = json.valueToTree(event);
                fields.put(change.getKey(), change.getValue());
                var mismatch = json.treeToValue(fields, Reservation.class);
                fails("UNAVAILABLE", () -> ledger.rejected(mismatch));
            }
            assertThat(ledger.find(student, event.requestId()).status()).isEqualTo("PENDING");
            ledger.rejected(event);
            var wrongStudent = new Reservation(event.requestId(), "student:2", event.operation(), event.roundId(),
                    event.target(), event.teachingClassId(), event.enrollmentId(), event.status(), event.releaseAt());
            fails("UNAVAILABLE", () -> ledger.rejected(wrongStudent));
            assertThat(ledger.idleAvailability(1, 21)).isOne();
        }

        @Test
        void rejectedRegistrationReturnsOnlyItsOwnSeatCreditsAndTokensOnce() {
            hash("student:" + student, "used", "30");
            hash("occupied:" + student, "other-token", "existing-enrollment");
            hash("class:21", "tokens", "mon-1,course-A");
            hash("available", "21", "2");
            var other = ledger.reserve("student:2", "REGISTER", 1, "21", "other");
            var event = ledger.reserve(student, "REGISTER", 1, "21", "a");
            ledger.rejected(event);
            ledger.published(event); // an acknowledgement can arrive after compensation
            ledger.rejected(event);
            fails("UNAVAILABLE", () -> ledger.confirmed(event));
            assertThat(ledger.reserve(student, "REGISTER", 1, "21", "a").status()).isEqualTo("REJECTED");
            assertThat(ledger.pending(10)).containsExactly(other);
            assertThat(redis.opsForSet().members("dhu:rt:unsettled")).containsExactly(other.requestId());
            assertThat(redis.opsForHash().get(p + "unsettled-count", "21")).isEqualTo("1");
            assertThat(redis.opsForHash().get(p + "available", "21")).isEqualTo("1");
            assertThat(redis.opsForHash().get(p + "student:" + student, "used")).isEqualTo("30");
            assertThat(redis.opsForHash().entries(p + "occupied:" + student))
                    .containsOnly(java.util.Map.entry("other-token", "existing-enrollment"));
            assertThat(redis.opsForHash().hasKey(p + "active:" + student, "21")).isFalse();
            ledger.confirmed(other);
            assertThat(ledger.idleAvailability(1, 21)).isOne();
            var retry = ledger.reserve(student, "REGISTER", 1, "21", "new");
            ledger.rejected(event);
            ledger.confirmed(retry);
            fails("UNAVAILABLE", () -> ledger.rejected(retry));
            assertThat(ledger.idleAvailability(1, 21)).isZero();
        }

        @Test
        void rejectedPublishedWithdrawalUnlocksTheEnrollmentWithoutReleasingIt() {
            var registration = ledger.reserve(student, "REGISTER", 1, "21", "a");
            ledger.confirmed(registration);
            hash("round:1", "phase", "ADJUST", "withdraw", "HOLD");
            long due = System.currentTimeMillis() + 60_000;
            redis.opsForZSet().add(p + "releases:1", Long.toString(due), due);
            var withdraw = ledger.reserve(student, "WITHDRAW", 1, registration.enrollmentId(), "b");
            ledger.published(withdraw);
            ledger.rejected(withdraw);
            ledger.rejected(withdraw);
            assertThat(ledger.find(student, withdraw.requestId()).status()).isEqualTo("REJECTED");
            assertThat(ledger.idleAvailability(1, 21)).isZero();
            assertThat(redis.opsForZSet().size("dhu:rt:holds")).isZero();
            assertThat(redis.opsForHash().get(p + "student:" + student, "used")).isEqualTo("100");
            assertThat(redis.opsForHash().get(p + "occupied:" + student, "mon-1"))
                    .isEqualTo(registration.enrollmentId());
            fails("UNAVAILABLE", () -> ledger.releaseCommitted(withdraw));
            assertThat(ledger.reserve(student, "WITHDRAW", 1, registration.enrollmentId(), "c").status())
                    .isEqualTo("PENDING");
        }

        @Test
        void rejectedWaitlistOperationsUnlockWithoutChangingMembershipOrCapacity() {
            hash("available", "21", "0");
            var first = ledger.reserve(student, "WAITLIST", 1, "21", "a");
            ledger.rejected(first);
            assertThat(ledger.waiting(student, 1, 21)).isFalse();
            var second = ledger.reserve(student, "WAITLIST", 1, "21", "b");
            ledger.confirmed(second);
            var cancel = ledger.reserve(student, "CANCEL_WAITLIST", 1, "21", "c");
            ledger.published(cancel);
            ledger.rejected(cancel);
            assertThat(ledger.waiting(student, 1, 21)).isTrue();
            assertThat(ledger.idleAvailability(1, 21)).isZero();
            var retry = ledger.reserve(student, "CANCEL_WAITLIST", 1, "21", "d");
            ledger.rejected(cancel);
            ledger.confirmed(retry);
            assertThat(ledger.waiting(student, 1, 21)).isFalse();
        }

        @Test
        void rejectionRequiresOriginalGenerationAndOwnershipBeforeAnyUndo() {
            var event = ledger.reserve(student, "REGISTER", 1, "21", "a");
            String old = redis.opsForValue().get("dhu:rt:active");
            redis.opsForValue().set("dhu:rt:v:new:ready", "1");
            redis.opsForValue().set("dhu:rt:active", "new");
            fails("UNAVAILABLE", () -> ledger.rejected(event));
            redis.opsForValue().set("dhu:rt:active", old);
            hash("occupied:" + student, "mon-1", "another-enrollment");
            fails("UNAVAILABLE", () -> ledger.rejected(event));
            assertThat(ledger.pending(10)).containsExactly(event);
            assertThat(redis.opsForHash().get(p + "available", "21")).isEqualTo("0");
            assertThat(redis.opsForHash().get(p + "student:" + student, "used")).isEqualTo("100");
            assertThat(redis.opsForHash().get(p + "active:" + student, "21")).isEqualTo(event.enrollmentId());
            assertThat(redis.opsForHash().get(p + "occupied:" + student, "mon-1")).isEqualTo("another-enrollment");
        }
    }

    static void fails(String code, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(RealtimeException.class,
                e -> assertThat(e.code()).isEqualTo(code));
    }
}
