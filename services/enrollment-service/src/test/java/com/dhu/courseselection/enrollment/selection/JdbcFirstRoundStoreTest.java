package com.dhu.courseselection.enrollment.selection;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.sql.DataSource;
import org.awaitility.Awaitility;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class JdbcFirstRoundStoreTest {
    private final long roundId = UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE;
    private final Instant now = Instant.parse("2030-01-01T00:00:00Z");
    private final Instant cutoff = now.plusSeconds(10);
    private final IntentKey key = new IntentKey(roundId, 2, 3);
    private DataSource source;
    private JdbcTemplate sql;

    @BeforeEach
    void prepareRound() {
        String url = System.getenv("T13_TEST_MYSQL_URL");
        source = url == null
                ? new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "")
                : new DriverManagerDataSource(url, System.getenv("T13_TEST_MYSQL_USER"), System.getenv("T13_TEST_MYSQL_PASSWORD"));
        JdbcFirstRoundStore.migrate(source);
        sql = new JdbcTemplate(source);
        sql.update("INSERT INTO fr_round(round_id,term_id,rule_version,opens_ms,closes_ms) VALUES(?,?,?,?,?)",
                roundId, 1, 8, now.toEpochMilli(), cutoff.toEpochMilli());
    }

    private JdbcFirstRoundStore storeAt(Instant instant) {
        return new JdbcFirstRoundStore(source, Clock.fixed(instant, ZoneOffset.UTC));
    }

    @Test
    void directoryPaginatesRealRoundsForTheRequestedTerm() {
        var store = storeAt(now);
        assertThat(store.list(1, roundId - 1, 1)).containsExactly(new FirstRound(roundId, 1, 8, now, cutoff));
        assertThat(store.list(1, roundId, 100)).noneMatch(round -> round.id() <= roundId);
        assertThat(store.list(roundId, 0, 100)).isEmpty();
    }

    @Test
    void concurrentDuplicatesHaveOneDurableReceipt() throws Exception {
        var store = storeAt(now);
        assertThat(store.find(roundId)).contains(new FirstRound(roundId, 1, 8, now, cutoff));
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var one = workers.submit(() -> { start.await(); return store.insertIfAbsent(new SubmittedIntent(key, 8, now)); });
            var two = workers.submit(() -> { start.await(); return store.insertIfAbsent(new SubmittedIntent(key, 8, now)); });
            start.countDown();
            assertThat(one.get(10, TimeUnit.SECONDS)).isEqualTo(two.get(10, TimeUnit.SECONDS));
        }
        assertThat(storeAt(cutoff).find(key)).contains(new SubmittedIntent(key, 8, now));
        assertThat(count("fr_intent")).isOne();
    }

    @Test
    void freezeAtDeadlineExposesStableCandidatesAndPreservesReplay() {
        var store = storeAt(now);
        var receipt = store.insertIfAbsent(new SubmittedIntent(key, 8, now));
        store.freezeDueRounds();
        assertThat(count("fr_frozen_candidate")).isZero();
        var after = storeAt(cutoff);
        var other = new IntentKey(roundId, 4, 3);
        assertThatThrownBy(() -> after.insertIfAbsent(new SubmittedIntent(other, 8, now)))
                .isInstanceOf(FirstRoundIntents.Rejected.class);
        after.freezeDueRounds();
        storeAt(cutoff.plusSeconds(1)).freezeDueRounds();
        assertThat(count("fr_frozen_candidate")).isOne();
        assertThat(sql.queryForObject("SELECT frozen_ms FROM fr_round WHERE round_id=?", Long.class, roundId))
                .isEqualTo(cutoff.toEpochMilli());
        assertThat(after.insertIfAbsent(new SubmittedIntent(key, 8, cutoff))).isEqualTo(receipt);
        assertThatThrownBy(() -> store.insertIfAbsent(new SubmittedIntent(other, 8, now)))
                .isInstanceOf(FirstRoundIntents.Rejected.class);
        assertThat(count("fr_intent")).isOne();
    }

    @Test
    void freezeRacingWithAnAcceptedWriteIncludesItsCommittedReceipt() throws Exception {
        var locked = new CountDownLatch(1);
        var finishWrite = new CountDownLatch(1);
        var admissionClock = mock(Clock.class);
        when(admissionClock.millis()).thenAnswer(call -> {
            locked.countDown();
            if (!finishWrite.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out while holding the round lock");
            }
            return now.toEpochMilli();
        });
        var writer = new JdbcFirstRoundStore(source, admissionClock);
        var after = storeAt(cutoff);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var writing = workers.submit(() -> writer.insertIfAbsent(new SubmittedIntent(key, 8, now)));
            try {
                assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
                var freezing = workers.submit(after::freezeDueRounds);
                assertThatThrownBy(() -> freezing.get(200, TimeUnit.MILLISECONDS))
                        .isInstanceOf(TimeoutException.class);
                finishWrite.countDown();
                assertThat(writing.get(10, TimeUnit.SECONDS).key()).isEqualTo(key);
                freezing.get(10, TimeUnit.SECONDS);
            } finally {
                finishWrite.countDown();
            }
        }
        assertThat(count("fr_frozen_candidate")).isOne();
    }

    @Test
    void configuredStorageProvidesBothSubmissionPortsAndSchedulesFreeze() {
        String name = "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        new ApplicationContextRunner()
                .withUserConfiguration(FirstRoundStorageConfiguration.class)
                .withPropertyValues("enrollment.first-round.jdbc-url=" + name, "enrollment.first-round.username=sa",
                        "enrollment.first-round.freeze-interval-ms=25")
                .run(context -> {
                    assertThat(context).hasSingleBean(IntentStore.class).hasSingleBean(FirstRoundLookup.class);
                    var jdbc = new JdbcTemplate(context.getBean(DataSource.class));
                    jdbc.update("INSERT INTO fr_round(round_id,term_id,rule_version,opens_ms,closes_ms) VALUES(1,1,1,0,1)");
                    Awaitility.await().atMost(5, TimeUnit.SECONDS).untilAsserted(() ->
                            assertThat(jdbc.queryForObject("SELECT frozen_ms FROM fr_round WHERE round_id=1", Long.class))
                                    .isPositive());
                });
    }

    @Test
    void mismatchedRulesCannotEnterBatch() {
        assertThatThrownBy(() -> storeAt(now).insertIfAbsent(new SubmittedIntent(key, 7, now)))
                .isInstanceOf(FirstRoundIntents.Rejected.class);
        assertThat(count("fr_intent")).isZero();
    }

    private int count(String table) {
        return sql.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE round_id=?", Integer.class, roundId);
    }
}
