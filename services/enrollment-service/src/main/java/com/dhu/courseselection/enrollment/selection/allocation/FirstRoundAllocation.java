package com.dhu.courseselection.enrollment.selection.allocation;

import com.dhu.courseselection.enrollment.selection.FirstRound;
import com.dhu.courseselection.enrollment.selection.IntentKey;
import com.dhu.courseselection.enrollment.selection.academic.FirstRoundAcademicSnapshot;
import com.dhu.courseselection.enrollment.selection.academic.JdbcAcademicSnapshots;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@ConditionalOnProperty(name = "enrollment.first-round.jdbc-url")
public final class FirstRoundAllocation {
    public enum Failure { ROUND_NOT_FOUND, ROUND_NOT_FROZEN, INPUT_UNAVAILABLE, NOT_DRAWN, NOT_PUBLISHED }
    public static final class Rejected extends RuntimeException {
        private final Failure reason;

        public Rejected(Failure reason) {
            super(reason.name());
            this.reason = reason;
        }

        public Failure reason() { return reason; }
    }

    public record Batch(long roundId, long ruleVersion, String state, int candidateCount, int admittedCount,
                        Instant drawnAt, Instant publishedAt) {}
    public record Outcome(long teachingClassId, String status, String reason) {}
    public record StudentResults(long roundId, long ruleVersion, boolean published, List<Outcome> outcomes) {}
    public record ClassBalance(long teachingClassId, int capacity, int occupiedBeforeDraw, int admitted, int remaining) {}
    public record Handoff(long roundId, long ruleVersion, String snapshotSha256, List<ClassBalance> classes) {}

    private record Window(FirstRound round, Long frozenAt) {}
    private final JdbcTemplate sql;
    private final TransactionTemplate tx;
    private final JdbcAcademicSnapshots snapshots;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public FirstRoundAllocation(@Qualifier("firstRoundDataSource") DataSource source) {
        this(source, Clock.systemUTC());
    }

    FirstRoundAllocation(DataSource source, Clock clock) {
        this.sql = new JdbcTemplate(source);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.snapshots = new JdbcAcademicSnapshots(source);
        this.clock = clock;
    }

    public Batch draw(long roundId, String operator) {
        requireOperator(operator);
        return tx.execute(status -> {
            var window = window(roundId, true);
            var existing = batch(roundId);
            if (existing.isPresent()) return existing.get();
            if (window.frozenAt() == null) throw new Rejected(Failure.ROUND_NOT_FROZEN);

            FirstRoundAcademicSnapshot facts;
            String digest;
            try {
                facts = snapshots.load(window.round()).orElseThrow(() -> new Rejected(Failure.INPUT_UNAVAILABLE));
                digest = sql.queryForObject("SELECT payload_sha256 FROM fr_academic_snapshot WHERE round_id=?",
                        String.class, roundId);
            } catch (IllegalArgumentException | DataAccessException invalidSnapshot) {
                throw new Rejected(Failure.INPUT_UNAVAILABLE);
            }
            var candidates = sql.query("SELECT student_id,class_id FROM fr_frozen_candidate WHERE round_id=?",
                    (row, n) -> new IntentKey(roundId, row.getLong(1), row.getLong(2)), roundId);
            byte[] seed = new byte[32];
            random.nextBytes(seed);
            var drawn = FirstRoundDraw.run(roundId, seed, facts, candidates);
            int admitted = drawn.balances().stream().mapToInt(ClassBalance::admitted).sum();
            sql.update("""
                    INSERT INTO fr_draw(round_id,rule_version,algorithm_version,seed_hex,payload_sha256,drawn_ms,
                        drawn_by,candidate_count,admitted_count,frozen_ms,candidate_sha256) VALUES(?,?,?,?,?,?,?,?,?,?,?)
                    """, roundId, window.round().ruleVersion(), FirstRoundDraw.VERSION, HexFormat.of().formatHex(seed),
                    digest, clock.millis(), operator, candidates.size(), admitted, window.frozenAt(),
                    FirstRoundDraw.candidateDigest(roundId, candidates));
            stage(roundId, drawn);
            return batch(roundId).orElseThrow();
        });
    }

    private void stage(long roundId, FirstRoundDraw.Drawn drawn) {
        sql.batchUpdate("""
                INSERT INTO fr_draw_class(round_id,class_id,capacity,occupied_before,admitted) VALUES(?,?,?,?,?)
                """, drawn.balances(), 500, (ps, value) -> {
            ps.setLong(1, roundId);
            ps.setLong(2, value.teachingClassId());
            ps.setInt(3, value.capacity());
            ps.setInt(4, value.occupiedBeforeDraw());
            ps.setInt(5, value.admitted());
        });
        sql.batchUpdate("""
                INSERT INTO fr_draw_result(round_id,student_id,class_id,priority_tier,lottery_key,outcome,reason)
                VALUES(?,?,?,?,?,?,?)
                """, drawn.decisions(), 500, (ps, value) -> {
            ps.setLong(1, roundId);
            ps.setLong(2, value.key().studentId());
            ps.setLong(3, value.key().teachingClassId());
            ps.setObject(4, value.tier(), java.sql.Types.INTEGER);
            ps.setString(5, value.lotteryKey());
            ps.setString(6, value.outcome());
            ps.setString(7, value.reason());
        });
    }

    public Batch publish(long roundId, String operator) {
        requireOperator(operator);
        return tx.execute(status -> {
            window(roundId, true);
            var draw = batch(roundId).orElseThrow(() -> new Rejected(Failure.NOT_DRAWN));
            if (draw.publishedAt() != null) return draw;
            sql.update("UPDATE fr_draw SET published_ms=?,published_by=? WHERE round_id=? AND published_ms IS NULL",
                    clock.millis(), operator, roundId);
            return batch(roundId).orElseThrow();
        });
    }

    public StudentResults results(long roundId, long studentId) {
        var round = window(roundId, false).round();
        if (batch(roundId).filter(b -> b.publishedAt() != null).isEmpty()) {
            return new StudentResults(roundId, round.ruleVersion(), false, List.of());
        }
        var outcomes = sql.query("""
                SELECT class_id,outcome,reason FROM fr_draw_result WHERE round_id=? AND student_id=? ORDER BY class_id
                """, (row, n) -> new Outcome(row.getLong(1), row.getString(2), row.getString(3)), roundId, studentId);
        return new StudentResults(roundId, round.ruleVersion(), true, outcomes);
    }

    public Handoff preview(long roundId, long afterTeachingClassId, int limit) {
        return balances(roundId, afterTeachingClassId, limit, false);
    }

    public Handoff handoff(long roundId, long afterTeachingClassId, int limit) {
        return balances(roundId, afterTeachingClassId, limit, true);
    }

    private Handoff balances(long roundId, long after, int limit, boolean publishedOnly) {
        validatePage(after, limit);
        var batch = requireBatch(roundId, publishedOnly);
        String digest = sql.queryForObject("SELECT payload_sha256 FROM fr_draw WHERE round_id=?", String.class, roundId);
        var classes = sql.query("""
                SELECT class_id,capacity,occupied_before,admitted FROM fr_draw_class
                WHERE round_id=? AND class_id>? ORDER BY class_id LIMIT ?
                """, (row, n) -> {
            int capacity = row.getInt(2);
            int occupied = row.getInt(3);
            int admitted = row.getInt(4);
            return new ClassBalance(row.getLong(1), capacity, occupied, admitted, capacity - occupied - admitted);
        }, roundId, after, limit);
        return new Handoff(roundId, batch.ruleVersion(), digest, classes);
    }

    public List<Long> winners(long roundId, long teachingClassId, long afterStudentId, int limit) {
        validatePage(afterStudentId, limit);
        requireBatch(roundId, true);
        return sql.queryForList("""
                SELECT student_id FROM fr_draw_result
                WHERE round_id=? AND class_id=? AND outcome='ADMITTED' AND student_id>? ORDER BY student_id LIMIT ?
                """, Long.class, roundId, teachingClassId, afterStudentId, limit);
    }

    private Batch requireBatch(long roundId, boolean publishedOnly) {
        window(roundId, false);
        var existing = batch(roundId).orElseThrow(() -> new Rejected(publishedOnly ? Failure.NOT_PUBLISHED : Failure.NOT_DRAWN));
        if (publishedOnly && existing.publishedAt() == null) throw new Rejected(Failure.NOT_PUBLISHED);
        return existing;
    }

    private Window window(long roundId, boolean lock) {
        String query = "SELECT term_id,rule_version,opens_ms,closes_ms,frozen_ms FROM fr_round WHERE round_id=?";
        return sql.query(lock ? query + " FOR UPDATE" : query, (row, n) ->
                new Window(new FirstRound(roundId, row.getLong(1), row.getLong(2),
                        Instant.ofEpochMilli(row.getLong(3)), Instant.ofEpochMilli(row.getLong(4))),
                        row.getObject(5, Long.class)), roundId).stream().findFirst()
                .orElseThrow(() -> new Rejected(Failure.ROUND_NOT_FOUND));
    }

    private Optional<Batch> batch(long roundId) {
        return sql.query("""
                SELECT rule_version,candidate_count,admitted_count,drawn_ms,published_ms FROM fr_draw WHERE round_id=?
                """, (row, n) -> {
            Instant published = row.getObject(5) == null ? null : Instant.ofEpochMilli(row.getLong(5));
            return new Batch(roundId, row.getLong(1), published == null ? "STAGED" : "PUBLISHED", row.getInt(2),
                    row.getInt(3), Instant.ofEpochMilli(row.getLong(4)), published);
        }, roundId).stream().findFirst();
    }

    private static void validatePage(long after, int limit) {
        if (after < 0 || limit < 1 || limit > 500) throw new IllegalArgumentException("Invalid page");
    }

    private static void requireOperator(String operator) {
        if (operator == null || operator.isBlank() || operator.length() > 255) {
            throw new IllegalArgumentException("Invalid operator");
        }
    }
}
