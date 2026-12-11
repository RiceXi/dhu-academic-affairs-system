package com.dhu.courseselection.enrollment.selection.academic;

import com.dhu.courseselection.enrollment.selection.AcademicEligibility;
import com.dhu.courseselection.enrollment.selection.FirstRound;
import com.dhu.courseselection.enrollment.selection.IntentKey;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

public final class JdbcAcademicSnapshots implements AcademicEligibility {
    private static final JsonMapper JSON = JsonMapper.builder().addModule(new JavaTimeModule())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS).build();
    private final JdbcTemplate sql;
    private final TransactionTemplate transaction;

    public JdbcAcademicSnapshots(DataSource source) {
        sql = new JdbcTemplate(source);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
    }

    public Optional<FirstRoundAcademicSnapshot> load(FirstRound round) {
        return sql.query("SELECT payload,payload_sha256 FROM fr_academic_snapshot WHERE round_id=? AND term_id=? AND rule_version=?",
                (row, n) -> {
                    String payload = row.getString("payload");
                    if (!sha256(payload).equals(row.getString("payload_sha256"))) throw invalid();
                    var snapshot = parse(payload);
                    if (snapshot.roundId() != round.id() || snapshot.termId() != round.termId()
                            || snapshot.ruleVersion() != round.ruleVersion() || !snapshot.capturedAt().isBefore(round.opensAt())) {
                        throw invalid();
                    }
                    return snapshot;
                }, round.id(), round.termId(), round.ruleVersion()).stream().findFirst();
    }

    @Override
    public Result assess(IntentKey key, FirstRound round) {
        if (key.roundId() != round.id()) return Result.UNAVAILABLE;
        try {
            return load(round).map(snapshot -> snapshot.assess(key.studentId(), key.teachingClassId()))
                    .orElse(Result.UNAVAILABLE);
        } catch (DataAccessException | IllegalArgumentException e) {
            return Result.UNAVAILABLE;
        }
    }

    /** Insert only, after remote verification, while holding the submission/freezer's round lock. */
    void install(String payload, FirstRoundAcademicSnapshot verified, Clock clock) {
        transaction.executeWithoutResult(status -> {
            var windows = sql.query("SELECT opens_ms FROM fr_round WHERE round_id=? AND term_id=? AND rule_version=? AND frozen_ms IS NULL FOR UPDATE",
                    (row, n) -> row.getLong(1), verified.roundId(), verified.termId(), verified.ruleVersion());
            var now = clock.instant();
            if (windows.isEmpty() || now.toEpochMilli() >= windows.getFirst() || verified.capturedAt().isAfter(now)) {
                throw invalid();
            }
            sql.update("INSERT INTO fr_academic_snapshot(round_id,term_id,rule_version,payload,payload_sha256) VALUES(?,?,?,?,?)",
                    verified.roundId(), verified.termId(), verified.ruleVersion(), payload, sha256(payload));
        });
    }

    static FirstRoundAcademicSnapshot parse(String payload) {
        try {
            var result = JSON.readValue(payload, FirstRoundAcademicSnapshot.class);
            if (result == null) throw invalid();
            return result;
        } catch (JsonProcessingException e) {
            throw invalid();
        }
    }

    static String sha256(String payload) {
        try {
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("First-round academic snapshot is missing, invalid or outside its import window");
    }
}
