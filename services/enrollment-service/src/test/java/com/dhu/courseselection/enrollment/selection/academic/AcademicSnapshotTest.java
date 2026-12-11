package com.dhu.courseselection.enrollment.selection.academic;

import static com.dhu.courseselection.enrollment.selection.AcademicEligibility.Result.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.ExpectedCount.manyTimes;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.dhu.courseselection.enrollment.selection.FirstRound;
import com.dhu.courseselection.enrollment.selection.IntentKey;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.function.Consumer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class AcademicSnapshotTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant OPEN = Instant.parse("2027-01-01T03:00:00Z");
    private static final FirstRound ROUND = new FirstRound(101, 93001, 5, OPEN, OPEN.plusSeconds(600));
    private static final IntentKey KEY = new IntentKey(101, 93001, 205);

    static String fixture() throws IOException {
        try (var stream = AcademicSnapshotTest.class.getResourceAsStream("/first-round/academic-snapshot.json")) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static FirstRoundAcademicSnapshot with(Consumer<ObjectNode> change) throws IOException {
        var json = (ObjectNode) JSON.readTree(fixture());
        change.accept(json);
        return JdbcAcademicSnapshots.parse(json.toString());
    }

    @Test
    void evaluatesFrozenRegistrationAudiencePrerequisitesCreditsRetakesAndDateIntervals() throws Exception {
        var snapshot = JdbcAcademicSnapshots.parse(fixture());
        assertThat(snapshot.assess(93001, 205)).isEqualTo(ELIGIBLE);
        assertThat(snapshot.assess(12, 205)).isEqualTo(UNAVAILABLE);
        assertThat(snapshot.assess(93001, 404)).isEqualTo(CLASS_NOT_FOUND);
        assertThat(with(d -> student(d).putArray("completedCourses")).assess(93001,205)).isEqualTo(INELIGIBLE);
        assertThat(with(d -> student(d).put("currentCredits",18)).assess(93001,205)).isEqualTo(INELIGIBLE);
        assertThat(with(d -> student(d).put("registered",false)).assess(93001,205)).isEqualTo(INELIGIBLE);
        assertThat(with(d -> student(d).put("active",false)).assess(93001,205)).isEqualTo(INELIGIBLE);
        assertThat(with(d -> student(d).put("majorCode","ANOTHER")).assess(93001,205)).isEqualTo(INELIGIBLE);
        assertThat(with(d -> student(d).put("gradeYear",2025)).assess(93001,205)).isEqualTo(INELIGIBLE);
        assertThat(with(d -> student(d).putArray("confirmedCourses").add("000031")).assess(93001,205)).isEqualTo(INELIGIBLE);
        assertThat(with(d -> student(d).putArray("completedCourses").add("FACTS-PREQ").add("000031"))
                .assess(93001,205)).isEqualTo(INELIGIBLE);
        assertThat(with(d -> ((ObjectNode) student(d).at("/confirmedSlots/0")).put("endsAt","10:00:01"))
                .assess(93001,205)).isEqualTo(INELIGIBLE);
        assertThat(with(d -> ((ObjectNode) d.get("rules")).remove("93001/205")).assess(93001,205)).isEqualTo(UNAVAILABLE);
        assertThatThrownBy(() -> with(d -> student(d).remove("completedCourses"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> with(d -> d.remove("transcriptVersion"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> with(d -> student(d).put("registered","true"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> with(d -> d.put("catalogComplete",false))).isInstanceOf(IllegalArgumentException.class);
    }

    private static ObjectNode student(ObjectNode root) {
        return (ObjectNode) root.at("/students/93001");
    }

    @Test
    void verifiesCampusDataThenInstallsOnceBeforeOpeningAndDetectsTampering() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        Flyway.configure().dataSource(source).locations("classpath:db/first-round").table("fr_schema_history").load().migrate();
        var sql = new JdbcTemplate(source);
        sql.update("INSERT INTO fr_round(round_id,term_id,rule_version,opens_ms,closes_ms) VALUES(101,93001,5,?,?)",
                OPEN.toEpochMilli(), ROUND.closesAt().toEpochMilli());
        var snapshots = new JdbcAcademicSnapshots(source);
        var builder = org.springframework.web.client.RestClient.builder();
        var server = org.springframework.test.web.client.MockRestServiceServer.bindTo(builder).build();
        var campus = new CampusAcademicClient(java.net.URI.create("https://campus.invalid"), builder.build());
        var facts = (ObjectNode) JSON.readTree("""
                {"termId":93001,"teachingClassId":205,"courseCode":"000031","termActive":true,
                 "teachingTaskStatus":"DRAFT","majorPriority":null,"capacity":30,"targetMajorCodes":["FACTS-MAJOR"],
                 "prerequisites":{"courseCode":"000031","version":1,"prerequisiteCourseCodes":["FACTS-PREQ"]},
                 "publishedSchedule":{"revision":2,"slots":[{"date":"2026-09-08","startsAt":"10:00","endsAt":"11:30"}]},
                 "student":{"studentId":93001,"active":true,"gradeYear":2026,"majorCode":"FACTS-MAJOR"},
                 "curriculumCredit":{"planId":93001,"planVersion":"FACTS-V1","credits":2.50}}
                """);
        server.expect(manyTimes(), request -> assertThat(request.getURI().getPath())
                        .isEqualTo("/api/v1/internal/academic/enrollment/terms/93001/teaching-classes/205"))
                .andRespond(request -> withSuccess(JSON.createObjectNode().put("code","OK").set("data",facts).toString(),
                        org.springframework.http.MediaType.APPLICATION_JSON).createResponse(request));
        var before = Clock.fixed(OPEN.minusSeconds(1), ZoneOffset.UTC);
        String payload = fixture();
        assertThat(snapshots.assess(KEY,ROUND)).isEqualTo(UNAVAILABLE);
        assertThatThrownBy(() -> AcademicSnapshotImport.importVerified(payload,campus,snapshots,Clock.fixed(OPEN,ZoneOffset.UTC)))
                .isInstanceOf(IllegalArgumentException.class);
        ((ObjectNode)facts.get("prerequisites")).put("version",2);
        assertThatThrownBy(() -> AcademicSnapshotImport.importVerified(payload,campus,snapshots,before))
                .isInstanceOf(IllegalArgumentException.class);
        ((ObjectNode)facts.get("prerequisites")).put("version",1);
        AcademicSnapshotImport.importVerified(payload,campus,snapshots,before);
        assertThat(snapshots.assess(KEY,ROUND)).isEqualTo(ELIGIBLE);
        assertThat(snapshots.assess(KEY,new FirstRound(101,93001,6,OPEN,ROUND.closesAt()))).isEqualTo(UNAVAILABLE);
        assertThatThrownBy(() -> AcademicSnapshotImport.importVerified(payload,campus,snapshots,before))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        sql.update("UPDATE fr_academic_snapshot SET payload=CONCAT(payload,' ') WHERE round_id=101");
        assertThat(snapshots.assess(KEY,ROUND)).isEqualTo(UNAVAILABLE);
    }
}
