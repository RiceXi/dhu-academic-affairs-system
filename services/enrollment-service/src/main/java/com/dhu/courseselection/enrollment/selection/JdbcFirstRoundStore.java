package com.dhu.courseselection.enrollment.selection;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

final class JdbcFirstRoundStore implements IntentStore, FirstRoundLookup, FirstRoundDirectory {
    private final JdbcTemplate sql;
    private final TransactionTemplate tx;
    private final Clock clock;

    JdbcFirstRoundStore(DataSource source, Clock clock) {
        this.sql = new JdbcTemplate(source);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.clock = clock;
    }

    static void migrate(DataSource source) {
        Flyway.configure().dataSource(source).locations("classpath:db/first-round")
                .table("fr_schema_history").load().migrate();
    }

    @Override
    public Optional<FirstRound> find(long roundId) {
        return sql.query("SELECT term_id,rule_version,opens_ms,closes_ms FROM fr_round WHERE round_id=?",
                (row, n) -> new FirstRound(roundId, row.getLong("term_id"), row.getLong("rule_version"),
                        Instant.ofEpochMilli(row.getLong("opens_ms")), Instant.ofEpochMilli(row.getLong("closes_ms"))),
                roundId).stream().findFirst();
    }

    @Override
    public List<FirstRound> list(long termId, long after, int limit) {
        return sql.query("""
                SELECT round_id, term_id, rule_version, opens_ms, closes_ms FROM fr_round
                WHERE term_id = ? AND round_id > ? ORDER BY round_id LIMIT ?
                """, (row, index) -> new FirstRound(row.getLong("round_id"), row.getLong("term_id"),
                row.getLong("rule_version"), Instant.ofEpochMilli(row.getLong("opens_ms")),
                Instant.ofEpochMilli(row.getLong("closes_ms"))), termId, after, limit);
    }

    @Override
    public Optional<SubmittedIntent> find(IntentKey key) {
        return sql.query("""
                SELECT rule_version,submitted_ms FROM fr_intent
                WHERE round_id=? AND student_id=? AND class_id=?
                """, (row, n) -> new SubmittedIntent(key, row.getLong("rule_version"),
                        Instant.ofEpochMilli(row.getLong("submitted_ms"))),
                key.roundId(), key.studentId(), key.teachingClassId()).stream().findFirst();
    }

    @Override
    public SubmittedIntent insertIfAbsent(SubmittedIntent intent) {
        return tx.execute(status -> {
            IntentKey key = intent.key();
            var rounds = sql.query("""
                    SELECT rule_version,opens_ms,closes_ms,frozen_ms FROM fr_round WHERE round_id=? FOR UPDATE
                    """, (row, n) -> new Window(row.getLong("rule_version"), row.getLong("opens_ms"),
                            row.getLong("closes_ms"), row.getObject("frozen_ms") != null), key.roundId());
            if (rounds.isEmpty()) {
                throw new FirstRoundIntents.Rejected(FirstRoundIntents.Failure.ROUND_CLOSED);
            }
            return find(key).orElseGet(() -> insertNew(intent, rounds.getFirst()));
        });
    }

    private SubmittedIntent insertNew(SubmittedIntent intent, Window round) {
        long now = clock.millis(); // Recheck after taking the same row lock as the freezer.
        long submitted = intent.submittedAt().toEpochMilli();
        if (round.frozen() || now < round.opens() || now >= round.closes()
                || submitted < round.opens() || submitted >= round.closes()) {
            throw new FirstRoundIntents.Rejected(FirstRoundIntents.Failure.ROUND_CLOSED);
        }
        if (round.version() != intent.ruleVersion()) {
            throw new FirstRoundIntents.Rejected(FirstRoundIntents.Failure.ACADEMIC_DATA_UNAVAILABLE);
        }
        IntentKey key = intent.key();
        sql.update("""
                INSERT INTO fr_intent(round_id,student_id,class_id,rule_version,submitted_ms) VALUES(?,?,?,?,?)
                """, key.roundId(), key.studentId(), key.teachingClassId(), intent.ruleVersion(), submitted);
        return new SubmittedIntent(key, intent.ruleVersion(), Instant.ofEpochMilli(submitted));
    }

    @Scheduled(fixedDelayString = "${enrollment.first-round.freeze-interval-ms:5000}")
    void freezeDueRounds() {
        long now = clock.millis();
        sql.update("UPDATE fr_round SET frozen_ms=? WHERE frozen_ms IS NULL AND closes_ms<=?", now, now);
    }

    private record Window(long version, long opens, long closes, boolean frozen) {}
}
