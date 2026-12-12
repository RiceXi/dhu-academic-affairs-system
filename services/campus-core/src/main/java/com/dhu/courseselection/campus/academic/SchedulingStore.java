package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.common.api.PageResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Time;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.dhu.courseselection.campus.academic.Scheduling.*;

@Repository
class SchedulingStore {
    private static final String TIMETABLE_FROM = """
            FROM schedule_entry e JOIN teaching_class c ON c.id = e.teaching_class_id
            JOIN teaching_task t ON t.id = c.task_id JOIN course cr ON cr.id = t.course_id
            """;
    private static final String TIMETABLE_ROWS = """
            SELECT e.*, c.selection_no, c.class_no, t.course_name_snapshot, cr.code AS course_code
            """ + TIMETABLE_FROM;
    private static final String TIMETABLE_ORDER = " ORDER BY e.teaching_date, e.starts_at, e.teaching_class_id";
    private final JdbcClient jdbc;
    private final JdbcTemplate batch;
    private final ObjectMapper json;

    SchedulingStore(JdbcClient jdbc, JdbcTemplate batch, ObjectMapper json) {
        this.jdbc = jdbc;
        this.batch = batch;
        this.json = json;
    }

    Optional<Term> term(String code, boolean lock) {
        return jdbc.sql("SELECT id, code, starts_on, ends_on FROM academic_term WHERE code = :code"
                        + (lock ? " FOR UPDATE" : "")).param("code", code)
                .query((row, index) -> new Term(row.getLong("id"), row.getString("code"),
                        row.getObject("starts_on", LocalDate.class), row.getObject("ends_on", LocalDate.class)))
                .optional();
    }

    Optional<StoredDraft> draft(long term) {
        return jdbc.sql("SELECT revision, draft_body FROM schedule_draft WHERE term_id = :term")
                .param("term", term).query((row, index) -> new StoredDraft(row.getLong("revision"),
                        plan(row.getString("draft_body")))).optional();
    }

    void saveDraft(long term, long revision, Plan plan) {
        String sql = revision == 1 ? """
                INSERT INTO schedule_draft (term_id, revision, draft_body) VALUES (:term, :revision, :body)
                """ : """
                UPDATE schedule_draft SET revision = :revision, draft_body = :body, updated_at = CURRENT_TIMESTAMP
                WHERE term_id = :term
                """;
        try {
            jdbc.sql(sql).param("term", term).param("revision", revision)
                    .param("body", json.writeValueAsString(plan)).update();
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Cannot serialize schedule draft", exception);
        }
    }

    private Plan plan(String body) {
        try {
            return json.readValue(body, Plan.class);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Cannot read schedule draft", exception);
        }
    }

    Map<Long, Section> sections(long term) {
        Map<Long, Section> sections = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT c.id, c.capacity, t.id AS teacher_id, t.code AS teacher_code, t.active AS teacher_active
                FROM teaching_class c
                LEFT JOIN teaching_class_teacher ct ON ct.teaching_class_id = c.id
                LEFT JOIN teacher t ON t.id = ct.teacher_id
                WHERE c.term_id = :term ORDER BY c.id, t.code
                """).param("term", term).query((row, index) -> {
            long id = row.getLong("id");
            return new SectionRow(id, row.getInt("capacity"), row.getObject("teacher_id", Long.class),
                    row.getString("teacher_code"), row.getBoolean("teacher_active"));
        }).list().forEach(row -> {
            var section = sections.computeIfAbsent(row.id(),
                    id -> new Section(id, row.capacity(), new ArrayList<>()));
            if (row.teacherId() != null) {
                section.teachers().add(new Teacher(row.teacherId(), row.teacherCode(), row.teacherActive()));
            }
        });
        return sections;
    }

    Map<String, Long> classGroups() {
        Map<String, Long> groups = new LinkedHashMap<>();
        jdbc.sql("SELECT id, code FROM class_group WHERE active = TRUE ORDER BY id")
                .query((row, index) -> Map.entry(row.getString("code"), row.getLong("id"))).list()
                .forEach(entry -> groups.put(entry.getKey(), entry.getValue()));
        return groups;
    }

    List<String> activeTeacherCodes() {
        return jdbc.sql("SELECT code FROM teacher WHERE active = TRUE").query(String.class).list();
    }

    Optional<Publication> latest(long term) {
        return jdbc.sql("""
                SELECT id, revision, entry_count, published_at FROM schedule_publish_log
                WHERE term_id = :term ORDER BY revision DESC LIMIT 1
                """).param("term", term).query(this::publication).optional();
    }

    Optional<Long> previousPublicationId(long term, long revision) {
        return jdbc.sql("""
                SELECT id FROM schedule_publish_log
                WHERE term_id = :term AND revision < :revision ORDER BY revision DESC LIMIT 1
                """).param("term", term).param("revision", revision).query(Long.class).optional();
    }

    Publication publish(long term, long revision, String actor, List<Entry> entries,
                        Map<Long, Section> sections, Map<Long, List<Long>> groups) {
        long id = AcademicSql.insertWithKey(jdbc.sql("""
                INSERT INTO schedule_publish_log (term_id, revision, actor, entry_count)
                VALUES (:term, :revision, :actor, :count)
                """).param("term", term).param("revision", revision)
                .param("actor", actor.substring(0, Math.min(actor.length(), 64))).param("count", entries.size()));
        batch.batchUpdate("""
                INSERT INTO schedule_entry (publication_id, teaching_class_id, week_no, teaching_date,
                    first_period, last_period, starts_at, ends_at, room_code, campus_code)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, entries, 256, (statement, entry) -> {
            statement.setLong(1, id);
            statement.setLong(2, entry.teachingClassId());
            statement.setInt(3, entry.week());
            statement.setDate(4, Date.valueOf(entry.date()));
            statement.setInt(5, entry.firstPeriod());
            statement.setInt(6, entry.lastPeriod());
            statement.setTime(7, Time.valueOf(entry.startsAt()));
            statement.setTime(8, Time.valueOf(entry.endsAt()));
            statement.setString(9, entry.roomCode());
            statement.setString(10, entry.campusCode());
        });
        var teachers = sections.values().stream()
                .flatMap(section -> section.teachers().stream().map(teacher -> new Link(section.id(), teacher.id())))
                .toList();
        var classGroups = groups.entrySet().stream()
                .flatMap(section -> section.getValue().stream().map(group -> new Link(section.getKey(), group)))
                .toList();
        saveLinks("""
                INSERT INTO schedule_published_teacher (publication_id, teaching_class_id, teacher_id) VALUES (?, ?, ?)
                """, id, teachers);
        saveLinks("""
                INSERT INTO schedule_published_group (publication_id, teaching_class_id, class_group_id) VALUES (?, ?, ?)
                """, id, classGroups);
        return jdbc.sql("SELECT id, revision, entry_count, published_at FROM schedule_publish_log WHERE id = :id")
                .param("id", id).query(this::publication).single();
    }

    private void saveLinks(String sql, long publication, List<Link> links) {
        batch.batchUpdate(sql, links, 256, (statement, link) -> {
            statement.setLong(1, publication);
            statement.setLong(2, link.section());
            statement.setLong(3, link.person());
        });
    }

    private Publication publication(ResultSet row, int index) throws SQLException {
        return new Publication(row.getLong("id"), row.getLong("revision"), row.getInt("entry_count"),
                row.getTimestamp("published_at").toInstant());
    }

    Optional<Long> personId(PersonKind kind, String code) {
        String sql = kind == PersonKind.TEACHER ? "SELECT id FROM teacher WHERE code = :code AND active = TRUE"
                : "SELECT id FROM student WHERE code = :code AND active = TRUE";
        return jdbc.sql(sql).param("code", code).query(Long.class).optional();
    }

    boolean bind(long user, PersonKind kind, long person) {
        Long teacher = kind == PersonKind.TEACHER ? person : null;
        Long student = kind == PersonKind.STUDENT ? person : null;
        var existing = jdbc.sql("SELECT teacher_id, student_id FROM timetable_account WHERE user_id = :user")
                .param("user", user).query((row, index) -> new Binding(row.getObject("teacher_id", Long.class),
                        row.getObject("student_id", Long.class))).optional();
        if (existing.filter(new Binding(teacher, student)::equals).isPresent()) return false;
        String sql = existing.isEmpty() ? """
                INSERT INTO timetable_account (user_id, teacher_id, student_id) VALUES (:user, :teacher, :student)
                """ : """
                UPDATE timetable_account SET teacher_id = :teacher, student_id = :student WHERE user_id = :user
                """;
        jdbc.sql(sql).param("user", user).param("teacher", teacher).param("student", student).update();
        return true;
    }

    Optional<Audience> audience(long user) {
        return jdbc.sql("""
                SELECT t.id AS teacher_id, s.class_group_id AS student_group
                FROM timetable_account ta
                LEFT JOIN teacher t ON t.id = ta.teacher_id AND t.active = TRUE
                LEFT JOIN student s ON s.id = ta.student_id AND s.active = TRUE
                WHERE ta.user_id = :user AND (t.id IS NOT NULL OR s.id IS NOT NULL)
                """).param("user", user).query((row, index) -> new Audience(
                        row.getObject("teacher_id", Long.class), row.getObject("student_group", Long.class))).optional();
    }

    List<Lesson> timetable(long publication, int week, Audience audience) {
        String join = audience.teacher() != null ? """
                JOIN schedule_published_teacher a ON a.publication_id = e.publication_id
                    AND a.teaching_class_id = e.teaching_class_id AND a.teacher_id = :person
                """ : """
                JOIN schedule_published_group a ON a.publication_id = e.publication_id
                    AND a.teaching_class_id = e.teaching_class_id AND a.class_group_id = :person
                """;
        return lessons(jdbc.sql(TIMETABLE_ROWS + join + """
                WHERE e.publication_id = :publication AND e.week_no = :week
                """ + TIMETABLE_ORDER).param("person", audience.teacher() != null ? audience.teacher() : audience.studentGroup())
                .param("publication", publication).param("week", week));
    }

    List<Lesson> enrolledTimetable(long publication, int week, List<Long> classIds) {
        if (classIds.isEmpty()) return List.of();
        return lessons(jdbc.sql(TIMETABLE_ROWS + """
                WHERE e.publication_id = :publication AND e.week_no = :week AND e.teaching_class_id IN (:classes)
                """ + TIMETABLE_ORDER).param("publication", publication).param("week", week).param("classes", classIds));
    }

    PageResponse<Lesson> publishedWeek(long publication, int week, String courseCode, int page, int size) {
        String where = """
                WHERE e.publication_id = :publication AND e.week_no = :week
                    AND (:course = '' OR cr.code = :course)
                """;
        long total = jdbc.sql("SELECT COUNT(*) " + TIMETABLE_FROM + where)
                .param("publication", publication).param("week", week).param("course", courseCode)
                .query(Long.class).single();
        var rows = lessons(jdbc.sql(TIMETABLE_ROWS + where + TIMETABLE_ORDER + " LIMIT :size OFFSET :offset")
                .param("publication", publication).param("week", week).param("course", courseCode)
                .param("size", size).param("offset", (page - 1L) * size));
        return new PageResponse<>(rows, total, page, size);
    }

    private List<Lesson> lessons(JdbcClient.StatementSpec query) {
        return query.query((row, index) -> new Lesson(
                        row.getLong("teaching_class_id"), row.getString("course_code"),
                        row.getString("course_name_snapshot"), row.getString("selection_no"), row.getString("class_no"),
                        row.getObject("teaching_date", LocalDate.class), row.getInt("first_period"), row.getInt("last_period"),
                        row.getObject("starts_at", LocalTime.class), row.getObject("ends_at", LocalTime.class),
                        row.getString("room_code"), row.getString("campus_code"))).list();
    }

    record Term(long id, String code, LocalDate starts, LocalDate ends) {
    }

    record StoredDraft(long revision, Plan plan) {
    }

    record Teacher(long id, String code, boolean active) {
    }

    record Section(long id, int capacity, List<Teacher> teachers) {
    }

    record Audience(Long teacher, Long studentGroup) {
    }

    private record Binding(Long teacher, Long student) {
    }

    private record SectionRow(long id, int capacity, Long teacherId, String teacherCode, boolean teacherActive) {
    }

    private record Link(long section, long person) {
    }
}
