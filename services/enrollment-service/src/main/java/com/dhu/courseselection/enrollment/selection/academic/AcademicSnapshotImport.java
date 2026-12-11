package com.dhu.courseselection.enrollment.selection.academic;

import com.dhu.courseselection.enrollment.selection.academic.FirstRoundAcademicSnapshot.CandidateRule;
import com.dhu.courseselection.enrollment.selection.academic.FirstRoundAcademicSnapshot.Slot;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Operator-side entry point. Credentials come from deployment secrets, never command-line arguments. */
public final class AcademicSnapshotImport {
    private AcademicSnapshotImport() {}

    public static void main(String[] args) {
        try {
            if (args.length != 1) throw new IllegalArgumentException();
            var path = Path.of(args[0]);
            if (Files.size(path) > 16_777_215) throw new IllegalArgumentException();
            String payload = Files.readString(path, StandardCharsets.UTF_8);
            var campus = new CampusAcademicClient(env("ACADEMIC_BASE_URL"), env("ACADEMIC_TOKEN"));
            var source = new DriverManagerDataSource(env("JDBC_URL"), env("USERNAME"),
                    System.getenv("ENROLLMENT_FIRST_ROUND_PASSWORD"));
            importVerified(payload, campus, new JdbcAcademicSnapshots(source), Clock.systemUTC());
            System.out.println("Imported academic snapshot SHA-256 " + JdbcAcademicSnapshots.sha256(payload));
        } catch (Exception e) {
            // Exceptions from the database, HTTP client and Jackson can contain sensitive input.
            System.err.println("Snapshot import failed. Check required inputs, campus facts, round window and schema.");
            System.exit(1);
        }
    }

    static void importVerified(String payload, CampusAcademicClient campus, JdbcAcademicSnapshots snapshots, Clock clock) {
        var snapshot = JdbcAcademicSnapshots.parse(payload);
        for (long classId : snapshot.classes().keySet()) {
            verifyClass(snapshot, classId, campus.classFacts(snapshot.termId(), classId, null));
        }
        for (var entry : snapshot.rules().entrySet()) {
            String[] ids = entry.getKey().split("/");
            long studentId = Long.parseLong(ids[0]);
            long classId = Long.parseLong(ids[1]);
            var facts = campus.classFacts(snapshot.termId(), classId, studentId);
            verifyClass(snapshot, classId, facts);
            var expected = snapshot.students().get(studentId);
            var profile = facts.path("student");
            check(integer(profile, "studentId") == studentId && bool(profile, "active") == expected.active()
                    && integer(profile, "gradeYear") == expected.gradeYear()
                    && expected.majorCode().equals(profile.path("majorCode").textValue()));
            verifyCredit(entry.getValue(), facts.path("curriculumCredit"));
        }
        snapshots.install(payload, snapshot, clock);
    }

    private static void verifyClass(FirstRoundAcademicSnapshot snapshot, long classId, JsonNode facts) {
        var expected = snapshot.classes().get(classId);
        check(integer(facts, "termId") == snapshot.termId() && integer(facts, "teachingClassId") == classId
                && expected.courseCode().equals(facts.path("courseCode").textValue())
                && expected.termActive() == bool(facts, "termActive")
                && expected.taskStatus().equals(facts.path("teachingTaskStatus").textValue())
                && expected.capacity() == integer(facts, "capacity")
                && expected.targetMajorCodes().equals(codes(facts.path("targetMajorCodes"))));
        var priority = facts.path("majorPriority");
        check((priority.isNull() || priority.isTextual()) && java.util.Objects.equals(expected.majorPriority(), priority.textValue()));
        var prerequisite = facts.path("prerequisites");
        check(expected.courseCode().equals(prerequisite.path("courseCode").textValue())
                && expected.prerequisiteVersion() == integer(prerequisite, "version")
                && expected.prerequisiteCourses().equals(codes(prerequisite.path("prerequisiteCourseCodes"))));
        var schedule = facts.path("publishedSchedule");
        check(snapshot.scheduleRevision() == integer(schedule, "revision") && schedule.path("slots").isArray());
        var slots = new ArrayList<Slot>();
        for (var slot : schedule.get("slots")) {
            slots.add(new Slot(LocalDate.parse(slot.path("date").asText()), LocalTime.parse(slot.path("startsAt").asText()),
                    LocalTime.parse(slot.path("endsAt").asText())));
        }
        check(slots.equals(expected.slots()));
    }

    private static void verifyCredit(CandidateRule rule, JsonNode credit) {
        if (rule.planId() == null) {
            // A reviewed round credit source is required by the snapshot constructor.
            check(credit.isMissingNode() || credit.isNull());
            return;
        }
        check(integer(credit, "planId") == rule.planId() && rule.creditSourceVersion().equals(credit.path("planVersion").textValue())
                && credit.path("credits").isNumber() && rule.courseCredits().compareTo(credit.get("credits").decimalValue()) == 0);
    }

    private static boolean bool(JsonNode node, String key) {
        check(node.path(key).isBoolean());
        return node.get(key).booleanValue();
    }

    private static long integer(JsonNode node, String key) {
        var n = node.path(key);
        check(n.isIntegralNumber() && n.canConvertToLong());
        return n.longValue();
    }

    private static Set<String> codes(JsonNode list) {
        check(list.isArray());
        var result = new HashSet<String>();
        for (var item : list) check(item.isTextual() && !item.textValue().isBlank() && result.add(item.textValue()));
        return result;
    }

    private static void check(boolean matches) {
        if (!matches) throw new IllegalArgumentException("Academic source does not match the round snapshot");
    }

    private static String env(String suffix) {
        String value = System.getenv("ENROLLMENT_FIRST_ROUND_" + suffix);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing snapshot import setting");
        return value;
    }
}
