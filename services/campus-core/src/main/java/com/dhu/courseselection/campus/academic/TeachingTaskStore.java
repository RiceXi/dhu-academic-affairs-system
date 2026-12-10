package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.api.PageResponse;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.dhu.courseselection.campus.academic.AcademicSql.insertWithKey;
import static com.dhu.courseselection.campus.academic.TeachingTask.*;

@Repository
class TeachingTaskStore {
    private static final String SELECT_TASK = """
            SELECT t.*, a.code AS term_code, c.code AS course_code, d.code AS department_code
            FROM teaching_task t
            JOIN academic_term a ON a.id = t.term_id
            JOIN course c ON c.id = t.course_id
            JOIN department d ON d.id = t.department_id
            """;
    private final JdbcClient jdbc;

    TeachingTaskStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    long lockTerm(String code) {
        return jdbc.sql("SELECT id FROM academic_term WHERE code = :code FOR UPDATE")
                .param("code", code).query(Long.class).optional()
                .orElseThrow(() -> invalid("学期编号不存在"));
    }

    long departmentId(String code) {
        return jdbc.sql("SELECT id FROM department WHERE code = :code")
                .param("code", code).query(Long.class).optional()
                .orElseThrow(() -> invalid("开课学院编号不存在"));
    }

    Optional<Existing> find(long termId, String courseCode, long departmentId) {
        return jdbc.sql("""
                SELECT t.id, t.fingerprint
                FROM teaching_task t JOIN course c ON c.id = t.course_id
                WHERE t.term_id = :term AND c.code = :course AND t.department_id = :department
                """).param("term", termId).param("course", courseCode).param("department", departmentId)
                .query((row, index) -> new Existing(row.getLong("id"), row.getString("fingerprint"))).optional();
    }

    Optional<String> termCode(long taskId) {
        return jdbc.sql("""
                SELECT a.code FROM teaching_task t JOIN academic_term a ON a.id = t.term_id WHERE t.id = :task
                """).param("task", taskId).query(String.class).optional();
    }

    boolean hasPublishedSchedule(long termId) {
        return jdbc.sql("SELECT 1 FROM schedule_publish_log WHERE term_id = :term LIMIT 1")
                .param("term", termId).query(Integer.class).optional().isPresent();
    }

    long insert(Request request, long term, long department, String fingerprint) {
        long course = AcademicSql.ensureCourse(jdbc, request.courseCode(), request.courseName());
        var source = request.source() == null
                ? new CurriculumPlan.Source(null, null, null, null, null, null) : request.source();
        long task = insertWithKey(jdbc.sql("""
                INSERT INTO teaching_task (term_id, course_id, department_id, course_name_snapshot,
                    source_id, source_url, fetched_at, content_hash, parser_version, raw_file_id, fingerprint)
                VALUES (:term, :course, :department, :name, :sourceId, :url, :fetchedAt, :hash, :parser, :raw, :fingerprint)
                """).param("term", term).param("course", course).param("department", department)
                .param("name", request.courseName()).param("sourceId", source.sourceId()).param("url", source.sourceUrl())
                .param("fetchedAt", source.fetchedAt()).param("hash", source.contentHash())
                .param("parser", source.parserVersion()).param("raw", source.rawFileId()).param("fingerprint", fingerprint));
        for (Section section : request.classes()) {
            insertClass(task, term, section);
        }
        return task;
    }

    private void insertClass(long task, long term, Section section) {
        var location = section.sourceLocation();
        long id = insertWithKey(jdbc.sql("""
                INSERT INTO teaching_class (task_id, term_id, selection_no, class_no, capacity, applied_count,
                    enrolled_count, major_priority, source_table, source_row)
                VALUES (:task, :term, :selection, :classNo, :capacity, :applied, :enrolled, :priority, :table, :row)
                """).param("task", task).param("term", term).param("selection", section.selectionNo())
                .param("classNo", section.classNo()).param("capacity", section.capacity())
                .param("applied", section.appliedCount()).param("enrolled", section.enrolledCount())
                .param("priority", section.majorPriority()).param("table", location == null ? null : location.table())
                .param("row", location == null ? null : location.row()));
        insertClassRelations(id, section);
    }

    void updateClass(long id, Section section) {
        jdbc.sql("""
                UPDATE teaching_class SET capacity = :capacity, major_priority = :priority, version = version + 1
                WHERE id = :classId
                """).param("classId", id).param("capacity", section.capacity())
                .param("priority", section.majorPriority()).update();
        jdbc.sql("DELETE FROM teaching_class_teacher WHERE teaching_class_id = :id").param("id", id).update();
        jdbc.sql("DELETE FROM teaching_class_major WHERE teaching_class_id = :id").param("id", id).update();
        jdbc.sql("""
                DELETE FROM class_meeting_period WHERE meeting_id IN (
                    SELECT id FROM class_meeting WHERE teaching_class_id = :id
                )
                """).param("id", id).update();
        jdbc.sql("DELETE FROM class_meeting WHERE teaching_class_id = :id").param("id", id).update();
        insertClassRelations(id, section);
    }

    private void insertClassRelations(long id, Section section) {
        for (String code : section.teacherCodes()) {
            int added = jdbc.sql("""
                    INSERT INTO teaching_class_teacher (teaching_class_id, teacher_id)
                    SELECT :section, id FROM teacher WHERE code = :code
                    """).param("section", id).param("code", code).update();
            if (added == 0) throw invalid("教师编号不存在 " + code);
        }
        for (String code : section.majorCodes()) {
            int added = jdbc.sql("""
                    INSERT INTO teaching_class_major (teaching_class_id, major_id)
                    SELECT :section, id FROM major WHERE code = :code
                    """).param("section", id).param("code", code).update();
            if (added == 0) throw invalid("面向专业编号不存在 " + code);
        }
        for (Meeting meeting : section.meetings()) {
            long meetingId = insertWithKey(jdbc.sql("""
                    INSERT INTO class_meeting (teaching_class_id, first_week, last_week, week_pattern,
                        day_of_week, campus, room)
                    VALUES (:section, :first, :last, :pattern, :day, :campus, :room)
                    """).param("section", id).param("first", meeting.firstWeek()).param("last", meeting.lastWeek())
                    .param("pattern", meeting.weekPattern()).param("day", meeting.dayOfWeek())
                    .param("campus", meeting.campus()).param("room", meeting.room()));
            for (int period : meeting.periods()) {
                jdbc.sql("INSERT INTO class_meeting_period (meeting_id, period_no) VALUES (:id, :period)")
                        .param("id", meetingId).param("period", period).update();
            }
        }
    }

    PageResponse<Summary> list(String termCode, String courseCode, int page, int size) {
        String filter = " WHERE a.code = :term";
        Map<String, Object> parameters = new HashMap<>(Map.of("term", termCode));
        if (courseCode != null) {
            filter += " AND c.code = :course";
            parameters.put("course", courseCode);
        }
        long count = jdbc.sql("SELECT COUNT(*) FROM (" + SELECT_TASK + filter + ") found")
                .params(parameters).query(Long.class).single();
        var rows = jdbc.sql(SELECT_TASK + filter + " ORDER BY t.id LIMIT :size OFFSET :offset")
                .params(parameters).param("size", size).param("offset", (page - 1L) * size)
                .query(this::summary).list();
        return new PageResponse<>(rows, count, page, size);
    }

    Optional<Detail> get(long id) {
        return jdbc.sql(SELECT_TASK + " WHERE t.id = :id").param("id", id).query((row, index) -> {
            String sourceId = row.getString("source_id");
            var source = sourceId == null ? null : new CurriculumPlan.Source(sourceId, row.getString("source_url"),
                    row.getString("fetched_at"), row.getString("content_hash"), row.getString("parser_version"),
                    row.getString("raw_file_id"));
            return new Detail(summary(row, index), source, List.of());
        }).optional().map(task -> new Detail(task.task(), task.source(), classes(id)));
    }

    private List<ClassDetail> classes(long task) {
        var teachers = codes(task, """
                SELECT l.teaching_class_id, r.code FROM teaching_class_teacher l
                JOIN teacher r ON r.id = l.teacher_id
                """);
        var majors = codes(task, """
                SELECT l.teaching_class_id, r.code FROM teaching_class_major l
                JOIN major r ON r.id = l.major_id
                """);
        var meetings = meetings(task);
        return jdbc.sql("SELECT * FROM teaching_class WHERE task_id = :task ORDER BY id").param("task", task)
                .query((row, index) -> {
                    long id = row.getLong("id");
                    Integer table = row.getObject("source_table", Integer.class);
                    Integer line = row.getObject("source_row", Integer.class);
                    return new ClassDetail(id, row.getInt("version"), new Section(
                            row.getString("selection_no"), row.getString("class_no"),
                            row.getInt("capacity"), row.getObject("applied_count", Integer.class),
                            row.getObject("enrolled_count", Integer.class), row.getString("major_priority"),
                            teachers.getOrDefault(id, List.of()), majors.getOrDefault(id, List.of()),
                            meetings.getOrDefault(id, List.of()),
                            table == null && line == null ? null : new Location(table, line)));
                }).list();
    }

    private Map<Long, List<String>> codes(long task, String join) {
        Map<Long, List<String>> result = new HashMap<>();
        jdbc.sql(join + " JOIN teaching_class c ON c.id = l.teaching_class_id"
                + " WHERE c.task_id = :task ORDER BY r.code").param("task", task)
                .query().listOfRows().forEach(row -> result
                        .computeIfAbsent(((Number) row.get("teaching_class_id")).longValue(), id -> new ArrayList<>())
                        .add((String) row.get("code")));
        return result;
    }

    private Map<Long, List<Meeting>> meetings(long task) {
        Map<Long, List<Integer>> periods = new HashMap<>();
        jdbc.sql("""
                SELECT p.meeting_id, p.period_no FROM class_meeting_period p JOIN class_meeting m ON m.id = p.meeting_id
                JOIN teaching_class c ON c.id = m.teaching_class_id
                WHERE c.task_id = :task ORDER BY p.period_no
                """).param("task", task).query().listOfRows().forEach(row -> periods
                .computeIfAbsent(((Number) row.get("meeting_id")).longValue(), id -> new ArrayList<>())
                .add(((Number) row.get("period_no")).intValue()));
        Map<Long, List<Meeting>> result = new HashMap<>();
        jdbc.sql("""
                SELECT m.* FROM class_meeting m JOIN teaching_class c ON c.id = m.teaching_class_id
                WHERE c.task_id = :task ORDER BY m.id
                """).param("task", task).query((row, index) -> {
            result.computeIfAbsent(row.getLong("teaching_class_id"), id -> new ArrayList<>())
                    .add(new Meeting(row.getInt("first_week"), row.getInt("last_week"), row.getString("week_pattern"),
                            row.getInt("day_of_week"), periods.getOrDefault(row.getLong("id"), List.of()),
                            row.getString("campus"), row.getString("room")));
            return row.getLong("id");
        }).list();
        return result;
    }

    private Summary summary(ResultSet row, int index) throws SQLException {
        return new Summary(row.getLong("id"), row.getString("term_code"), row.getString("course_code"),
                row.getString("course_name_snapshot"), row.getString("department_code"), row.getString("status"));
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, message);
    }

    record Existing(long id, String fingerprint) {
    }
}
