package com.dhu.courseselection.enrollment.selection.allocation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dhu.courseselection.enrollment.selection.FirstRound;
import com.dhu.courseselection.enrollment.selection.IntentKey;
import com.dhu.courseselection.enrollment.selection.academic.JdbcAcademicSnapshots;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class FirstRoundAllocationTest {
    private static final FirstRound ROUND = new FirstRound(101, 93001, 5,
            Instant.parse("2030-01-01T00:00:00Z"), Instant.parse("2030-01-02T00:00:00Z"));
    private JdbcTemplate sql;
    private DataSource source;
    private FirstRoundAllocation allocation;
    private ObjectNode fixture;

    @BeforeEach
    void setup() throws Exception {
        source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().dataSource(source).locations("classpath:db/first-round").table("fr_schema_history").load().migrate();
        sql = new JdbcTemplate(source);
        allocation = new FirstRoundAllocation(source, Clock.fixed(ROUND.closesAt().plusSeconds(1), ZoneOffset.UTC));
        sql.update("INSERT INTO fr_round(round_id,term_id,rule_version,opens_ms,closes_ms) VALUES(101,93001,5,?,?)",
                ROUND.opensAt().toEpochMilli(), ROUND.closesAt().toEpochMilli());
        try (var input = getClass().getResourceAsStream("/first-round/academic-snapshot.json")) {
            fixture = (ObjectNode) new ObjectMapper().readTree(input);
        }
    }

    @Test
    void missingRoundMissingFactsAndPrematurePublicationLeaveNoVisibleOutcome() {
        assertThatThrownBy(() -> allocation.draw(101, "operator")).hasMessage("ROUND_NOT_FROZEN");
        assertThatThrownBy(() -> allocation.draw(999, "operator")).hasMessage("ROUND_NOT_FOUND");
        freeze();
        assertThatThrownBy(() -> allocation.draw(101, "operator")).hasMessage("INPUT_UNAVAILABLE");
        assertThatThrownBy(() -> allocation.publish(101, "operator")).hasMessage("NOT_DRAWN");
        assertThatThrownBy(() -> allocation.handoff(101, 0, 100)).hasMessage("NOT_PUBLISHED");
        assertThat(allocation.results(101, 1).published()).isFalse();
        assertThat(allocation.results(101, 1).outcomes()).isEmpty();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM fr_draw", Integer.class)).isZero();
    }

    @Test
    void publicationIsAtomicAndIdempotentAndIncludesZeroApplicantClasses() throws Exception {
        objects("classes").set("206", objects("classes").get("205").deepCopy());
        objects("classes", "205").put("capacity", 3);
        copyStudent(93002, 1);
        install();
        intent(93002, 205);
        intent(93001, 205);
        freeze();
        var staged = allocation.draw(101, "first-drawer");
        assertThat(staged.candidateCount()).isEqualTo(2);
        assertThat(staged.admittedCount()).isOne();
        assertThat(allocation.draw(101, "second-drawer")).isEqualTo(staged);
        var preview = allocation.preview(101, 0, 1);
        assertThat(preview.classes()).containsExactly(new FirstRoundAllocation.ClassBalance(205, 3, 2, 1, 0));
        assertThat(allocation.results(101, 93001).outcomes()).isEmpty();
        assertThatThrownBy(() -> allocation.winners(101, 205, 0, 1)).hasMessage("NOT_PUBLISHED");

        var published = allocation.publish(101, "publisher");
        assertThat(published.state()).isEqualTo("PUBLISHED");
        assertThat(allocation.publish(101, "late-retry")).isEqualTo(published);
        assertThat(allocation.draw(101, "retry-draw")).isEqualTo(published);
        assertThat(allocation.handoff(101, 0, 1)).isEqualTo(preview);
        assertThat(allocation.handoff(101, 205, 1).classes())
                .containsExactly(new FirstRoundAllocation.ClassBalance(206, 30, 2, 0, 28));
        assertThat(allocation.handoff(101, 206, 10).classes()).isEmpty();
        assertThat(allocation.results(101, 93001).outcomes())
                .containsExactly(new FirstRoundAllocation.Outcome(205, "ADMITTED", "ALLOCATED"));
        assertThat(allocation.results(101, 93002).outcomes())
                .containsExactly(new FirstRoundAllocation.Outcome(205, "WAITLISTED", "CAPACITY"));
        assertThat(allocation.results(101, 7).outcomes()).isEmpty();
        assertThat(allocation.winners(101, 205, 0, 3)).containsExactly(93001L);
        assertThat(allocation.winners(101, 205, 93001, 3)).isEmpty();
        assertThat(sql.queryForObject("SELECT drawn_by FROM fr_draw", String.class)).isEqualTo("first-drawer");
        assertThat(sql.queryForObject("SELECT published_by FROM fr_draw", String.class)).isEqualTo("publisher");
        assertThat(sql.queryForObject("SELECT frozen_ms FROM fr_draw", Long.class)).isEqualTo(ROUND.closesAt().toEpochMilli());
        assertThat(sql.queryForObject("SELECT candidate_sha256 FROM fr_draw", String.class))
                .isEqualTo("aaa684bacbee77ae0bbad95e865cf7d54bd6c17f428ca03b0e4c9ef1f8aade81");
        assertThat(sql.queryForObject("SELECT seed_hex FROM fr_draw", String.class)).matches("[a-f0-9]{64}");
    }

    @Test
    void fixedSeedAndReorderedSubmissionsProduceTheKnownWinner() throws Exception {
        objects("classes", "205").put("capacity", 3);
        copyStudent(93002, 0);
        copyStudent(93003, 0);
        install();
        var facts = new JdbcAcademicSnapshots(source).load(ROUND).orElseThrow();
        var keys = new ArrayList<>(List.of(new IntentKey(101, 93002, 205), new IntentKey(101, 93003, 205),
                new IntentKey(101, 93001, 205)));
        var first = FirstRoundDraw.run(101, new byte[32], facts, keys);
        Collections.reverse(keys);
        assertThat(FirstRoundDraw.run(101, new byte[32], facts, keys)).isEqualTo(first);
        var winners = first.decisions().stream().filter(d -> d.outcome().equals("ADMITTED")).toList();
        assertThat(winners).singleElement().satisfies(d -> {
            assertThat(d.key().studentId()).isEqualTo(93001);
            assertThat(d.lotteryKey()).isEqualTo("9ac9c66c3d4bba896c674a7a2bbbab706dda74df6bcec73c346c73980a070c04");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"CREDIT_LIMIT", "TIME_CONFLICT", "DUPLICATE_COURSE"})
    void admitsOnlyOneOfIncompatibleChoices(String expectedReason) throws Exception {
        ObjectNode second = objects("classes", "205").deepCopy();
        if (!expectedReason.equals("DUPLICATE_COURSE")) second.put("courseCode", "OTHER");
        if (!expectedReason.equals("CREDIT_LIMIT")) objects("students", "93001").put("currentCredits", 0);
        if (!expectedReason.equals("TIME_CONFLICT")) {
            ((ObjectNode) second.get("slots").get(0)).put("date", "2026-09-09");
        }
        objects("classes").set("206", second);
        objects("rules").set("93001/206", objects("rules").get("93001/205").deepCopy());
        install();
        intent(93001, 206);
        intent(93001, 205);
        freeze();
        assertThat(allocation.draw(101, "draw").admittedCount()).isOne();
        allocation.publish(101, "publish");
        assertThat(allocation.results(101, 93001).outcomes()).extracting(FirstRoundAllocation.Outcome::reason)
                .containsExactlyInAnyOrder("ALLOCATED", expectedReason);
    }

    @Test
    void emptyFrozenCandidateSetPublishesTheOriginalBalance() throws Exception {
        install();
        freeze();
        var staged = allocation.draw(101, "drawer");
        assertThat(staged.candidateCount()).isZero();
        assertThat(staged.admittedCount()).isZero();
        allocation.publish(101, "publisher");
        assertThat(allocation.handoff(101, 0, 50).classes())
                .containsExactly(new FirstRoundAllocation.ClassBalance(205, 30, 2, 0, 28));
        assertThat(allocation.winners(101, 205, 0, 50)).isEmpty();
    }

    @Test
    void compatibleChoicesAtTheirExactCreditLimitAreBothAdmitted() throws Exception {
        ObjectNode second = objects("classes", "205").deepCopy().put("courseCode", "NEXT");
        ((ObjectNode) second.get("slots").get(0)).put("startsAt", "11:30:00").put("endsAt", "12:30:00");
        objects("classes").set("206", second);
        objects("rules").set("93001/206", objects("rules", "93001/205").deepCopy());
        objects("students", "93001").put("currentCredits", 15);
        install();
        intent(93001, 205);
        intent(93001, 206);
        freeze();
        assertThat(allocation.draw(101, "drawer").admittedCount()).isEqualTo(2);
        allocation.publish(101, "publisher");
        assertThat(allocation.results(101, 93001).outcomes()).extracting(FirstRoundAllocation.Outcome::status)
                .containsExactly("ADMITTED", "ADMITTED");
    }

    @Test
    void missingStudentAbortsWholeBatchAndEligibleRivalsNeverReceiveAnUnavailableDecision() throws Exception {
        install();
        intent(93001, 205);
        intent(93002, 205);
        freeze();
        assertThatThrownBy(() -> allocation.draw(101, "drawer")).hasMessage("INPUT_UNAVAILABLE");
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM fr_draw_class", Integer.class)).isZero();
    }

    @Test
    void ineligibleCandidateIsRejectedAndIndependentCandidateCanTakeTheSeat() throws Exception {
        copyStudent(93002, 1);
        objects("students", "93001").put("registered", false);
        install();
        intent(93001, 205);
        intent(93002, 205);
        freeze();
        assertThat(allocation.draw(101, "drawer").admittedCount()).isOne();
        allocation.publish(101, "publisher");
        assertThat(allocation.results(101, 93001).outcomes())
                .containsExactly(new FirstRoundAllocation.Outcome(205, "REJECTED", "ACADEMIC_INELIGIBLE"));
        assertThat(allocation.winners(101, 205, 0, 5)).containsExactly(93002L);
    }

    @Test
    void failedResultInsertRollsBackSeedBalancesAndPartialResults() throws Exception {
        install();
        intent(93001, 205);
        freeze();
        sql.update("ALTER TABLE fr_draw_result ADD CONSTRAINT fail_result CHECK(student_id <> 93001)");
        assertThatThrownBy(() -> allocation.draw(101, "drawer")).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM fr_draw", Integer.class)).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM fr_draw_class", Integer.class)).isZero();
        sql.update("ALTER TABLE fr_draw_result DROP CONSTRAINT fail_result");
        assertThat(allocation.draw(101, "drawer").admittedCount()).isOne();
    }

    @Test
    void simultaneousDrawsAndPublicationsShareOneCommittedBatch() throws Exception {
        install();
        intent(93001, 205);
        freeze();
        try (var workers = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var drawA = workers.submit(() -> { start.await(); return allocation.draw(101, "drawer-a"); });
            var drawB = workers.submit(() -> { start.await(); return allocation.draw(101, "drawer-b"); });
            start.countDown();
            assertThat(drawA.get()).isEqualTo(drawB.get());
            var publishStart = new CountDownLatch(1);
            var publishA = workers.submit(() -> { publishStart.await(); return allocation.publish(101, "publisher-a"); });
            var publishB = workers.submit(() -> { publishStart.await(); return allocation.publish(101, "publisher-b"); });
            publishStart.countDown();
            assertThat(publishA.get()).isEqualTo(publishB.get());
        }
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM fr_draw_result", Integer.class)).isOne();
        assertThat(allocation.winners(101, 205, 0, 10)).containsExactly(93001L);
    }

    private void freeze() {
        sql.update("UPDATE fr_round SET frozen_ms=closes_ms WHERE round_id=101");
    }

    private void intent(long student, long section) {
        sql.update("INSERT INTO fr_intent(round_id,student_id,class_id,rule_version,submitted_ms) VALUES(101,?,?,5,?)",
                student, section, ROUND.opensAt().toEpochMilli());
    }

    private void copyStudent(long id, int tier) {
        objects("students").set(String.valueOf(id), objects("students", "93001").deepCopy());
        objects("rules").set(id + "/205", objects("rules", "93001/205").deepCopy().put("priorityTier", tier));
    }

    private ObjectNode objects(String... path) {
        ObjectNode node = fixture;
        for (String name : path) node = (ObjectNode) node.get(name);
        return node;
    }

    private void install() throws Exception {
        String payload = fixture.toString();
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8)));
        sql.update("INSERT INTO fr_academic_snapshot(round_id,term_id,rule_version,payload,payload_sha256) VALUES(101,93001,5,?,?)",
                payload, digest);
    }
}
