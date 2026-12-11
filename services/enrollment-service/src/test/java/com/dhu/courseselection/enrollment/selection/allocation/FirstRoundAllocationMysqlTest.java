package com.dhu.courseselection.enrollment.selection.allocation;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@EnabledIfEnvironmentVariable(named = "T13_TEST_MYSQL_URL", matches = ".+")
class FirstRoundAllocationMysqlTest {
    @Test
    void simultaneousDrawsPreserveMysqlReservationsAndPublishThemExactlyOnce() throws Exception {
        var source = new DriverManagerDataSource(System.getenv("T13_TEST_MYSQL_URL"),
                System.getenv("T13_TEST_MYSQL_USER"), System.getenv("T13_TEST_MYSQL_PASSWORD"));
        Flyway.configure().dataSource(source).locations("classpath:db/first-round").table("fr_schema_history").load().migrate();
        var sql = new JdbcTemplate(source);
        var allocation = new FirstRoundAllocation(source);
        long round = UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE;
        try (var input = getClass().getResourceAsStream("/first-round/academic-snapshot.json")) {
            var document = (ObjectNode) new ObjectMapper().readTree(input);
            String payload = document.put("roundId", round).toString();
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8)));
            sql.update("INSERT INTO fr_round(round_id,term_id,rule_version,opens_ms,closes_ms) VALUES(?,93001,5,2000000000000,2000000000001)", round);
            sql.update("INSERT INTO fr_academic_snapshot(round_id,term_id,rule_version,payload,payload_sha256) VALUES(?,93001,5,?,?)",
                    round, payload, digest);
        }
        sql.update("INSERT INTO fr_intent(round_id,student_id,class_id,rule_version,submitted_ms) VALUES(?,93001,205,5,2000000000000)", round);
        sql.update("UPDATE fr_round SET frozen_ms=closes_ms WHERE round_id=?", round);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var a = workers.submit(() -> { start.await(); return allocation.draw(round, "drawer-a"); });
            var b = workers.submit(() -> { start.await(); return allocation.draw(round, "drawer-b"); });
            start.countDown();
            assertThat(a.get(20, TimeUnit.SECONDS)).isEqualTo(b.get(20, TimeUnit.SECONDS));
        }
        assertThat(allocation.results(round, 93001).published()).isFalse();
        var published = allocation.publish(round, "publisher");
        assertThat(allocation.publish(round, "retry")).isEqualTo(published);
        assertThat(allocation.handoff(round, 0, 50).classes())
                .containsExactly(new FirstRoundAllocation.ClassBalance(205, 30, 2, 1, 27));
        assertThat(allocation.winners(round, 205, 0, 50)).containsExactly(93001L);
    }
}
