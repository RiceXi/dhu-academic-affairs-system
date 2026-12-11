package com.dhu.courseselection.campus.academic;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.dhu.courseselection.campus.academic.AcademicSql.insertWithKey;
import static com.dhu.courseselection.campus.academic.CurriculumPlan.*;

@Repository
class CurriculumPlanStore {
    private static final String SELECT_PLAN = """
            SELECT p.*, m.code AS major_code
            FROM curriculum_plan p JOIN major m ON m.id = p.major_id
            """;
    private final JdbcClient jdbc;

    CurriculumPlanStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Long> findMajor(String code, boolean lock) {
        String sql = "SELECT id FROM major WHERE code = :code" + (lock ? " FOR UPDATE" : "");
        return jdbc.sql(sql).param("code", code).query(Long.class).optional();
    }

    Optional<Draft> findVersion(long majorId, DraftRequest request) {
        return jdbc.sql(SELECT_PLAN + " WHERE p.major_id = :major AND p.grade_year = :year AND p.plan_version = :version")
                .param("major", majorId).param("year", request.gradeYear()).param("version", request.planVersion())
                .query(this::plan).optional().map(this::loadCourses);
    }

    Optional<Draft> findById(long id) {
        return jdbc.sql(SELECT_PLAN + " WHERE p.id = :id").param("id", id)
                .query(this::plan).optional().map(this::loadCourses);
    }

    List<Version> versions(String majorCode, int gradeYear) {
        return jdbc.sql(SELECT_PLAN + " WHERE m.code = :major AND p.grade_year = :year ORDER BY p.id DESC")
                .param("major", majorCode).param("year", gradeYear).query(this::version).list();
    }

    Optional<Version> findVersionById(long id) {
        return jdbc.sql(SELECT_PLAN + " WHERE p.id = :id").param("id", id).query(this::version).optional();
    }

    Optional<Long> publishedId(long majorId, int gradeYear) {
        return jdbc.sql("""
                SELECT id FROM curriculum_plan
                WHERE major_id = :major AND grade_year = :year AND status = 'PUBLISHED'
                """).param("major", majorId).param("year", gradeYear).query(Long.class).optional();
    }

    boolean publishDraft(long id) {
        return jdbc.sql("UPDATE curriculum_plan SET status = 'PUBLISHED' WHERE id = :id AND status = 'DRAFT'")
                .param("id", id).update() == 1;
    }

    void archive(long id) {
        jdbc.sql("UPDATE curriculum_plan SET status = 'ARCHIVED' WHERE id = :id").param("id", id).update();
    }

    Optional<PublishedPlan> publishedForStudent(long userId) {
        return jdbc.sql(SELECT_PLAN + """
                JOIN class_group g ON g.major_id = p.major_id AND g.grade_year = p.grade_year
                JOIN student s ON s.class_group_id = g.id
                JOIN timetable_account a ON a.student_id = s.id
                WHERE a.user_id = :user AND s.active = TRUE AND p.status = 'PUBLISHED'
                """).param("user", userId).query(this::version).optional()
                .map(version -> new PublishedPlan(version, courses(version.id()).stream()
                        .map(course -> new PublishedCourse(course.courseCode(), course.courseName(), course.credits(),
                                course.suggestedTerm(), course.category(), course.courseNature(), course.hours()))
                        .toList()));
    }

    Optional<PublishedCredit> publishedCredit(String majorCode, int gradeYear, String courseCode) {
        return jdbc.sql("""
                SELECT p.id, p.plan_version, cc.credits
                FROM curriculum_plan p
                JOIN major m ON m.id = p.major_id
                JOIN curriculum_course cc ON cc.plan_id = p.id
                JOIN course c ON c.id = cc.course_id
                WHERE m.code = :major AND p.grade_year = :year AND p.status = 'PUBLISHED' AND c.code = :course
                """).param("major", majorCode).param("year", gradeYear).param("course", courseCode)
                .query((row, index) -> new PublishedCredit(row.getLong("id"), row.getString("plan_version"),
                        row.getBigDecimal("credits"))).optional();
    }

    long insert(long majorId, DraftRequest request) {
        Source source = request.source();
        long planId = insertWithKey(jdbc.sql("""
                INSERT INTO curriculum_plan (
                    grade_year, major_id, plan_version, effective_from, effective_to, total_credits,
                    source_id, source_url, fetched_at, content_hash, parser_version, raw_file_id
                ) VALUES (:year, :major, :version, :from, :to, :credits, :source, :url, :fetched, :hash, :parser, :raw)
                """)
                .param("year", request.gradeYear()).param("major", majorId).param("version", request.planVersion())
                .param("from", request.effectiveFrom()).param("to", request.effectiveTo())
                .param("credits", request.totalCredits()).param("source", source.sourceId())
                .param("url", source.sourceUrl()).param("fetched", source.fetchedAt())
                .param("hash", source.contentHash()).param("parser", source.parserVersion())
                .param("raw", source.rawFileId()));
        Map<String, Long> categories = new HashMap<>();
        for (Course course : request.courses()) {
            Long categoryId = null;
            if (course.category() != null) {
                categoryId = categories.computeIfAbsent(course.category(),
                        name -> insertCategory(planId, name, categories.size() + 1));
            }
            insertCourse(planId, categoryId, course);
        }
        return planId;
    }

    private long insertCategory(long planId, String name, int ordinal) {
        return insertWithKey(jdbc.sql("""
                INSERT INTO curriculum_category (plan_id, category_code, category_name) VALUES (:plan, :code, :name)
                """).param("plan", planId).param("code", "CAT-" + ordinal).param("name", name));
    }

    private void insertCourse(long planId, Long categoryId, Course course) {
        long courseId = AcademicSql.ensureCourse(jdbc, course.courseCode(), course.courseName());
        Hours hours = course.hours();
        Location location = course.sourceLocation();
        jdbc.sql("""
                INSERT INTO curriculum_course (
                    plan_id, course_id, category_id, course_name_snapshot, credits, total_hours, in_class_hours,
                    out_class_hours, computer_hours, lab_hours, suggested_term_code, course_nature,
                    source_page, source_table, source_row
                ) VALUES (:plan, :course, :category, :name, :credits, :total, :inClass,
                          :outClass, :computer, :lab, :term, :nature, :page, :table, :row)
                """)
                .param("plan", planId).param("course", courseId).param("category", categoryId)
                .param("name", course.courseName()).param("credits", course.credits()).param("total", hours.total())
                .param("inClass", hours.inClass()).param("outClass", hours.outClass())
                .param("computer", hours.computer()).param("lab", hours.lab()).param("term", course.suggestedTerm())
                .param("nature", course.courseNature()).param("page", location.page())
                .param("table", location.table()).param("row", location.row()).update();
    }

    private Draft plan(ResultSet row, int index) throws SQLException {
        var source = new Source(row.getString("source_id"), row.getString("source_url"), row.getString("fetched_at"),
                row.getString("content_hash"), row.getString("parser_version"), row.getString("raw_file_id"));
        return new Draft(row.getLong("id"), row.getInt("grade_year"), row.getString("major_code"),
                row.getString("plan_version"), row.getObject("effective_from", LocalDate.class),
                row.getObject("effective_to", LocalDate.class), row.getBigDecimal("total_credits"),
                row.getString("status"), source, List.of());
    }

    private Version version(ResultSet row, int index) throws SQLException {
        return new Version(row.getLong("id"), row.getInt("grade_year"), row.getString("major_code"),
                row.getString("plan_version"), row.getObject("effective_from", LocalDate.class),
                row.getObject("effective_to", LocalDate.class), row.getBigDecimal("total_credits"),
                row.getString("status"));
    }

    private Draft loadCourses(Draft draft) {
        return new Draft(draft.id(), draft.gradeYear(), draft.majorCode(), draft.planVersion(), draft.effectiveFrom(),
                draft.effectiveTo(), draft.totalCredits(), draft.status(), draft.source(), courses(draft.id()));
    }

    private List<Course> courses(long planId) {
        return jdbc.sql("""
                SELECT c.code, cc.*, cat.category_name
                FROM curriculum_course cc
                JOIN course c ON c.id = cc.course_id
                LEFT JOIN curriculum_category cat ON cat.plan_id = cc.plan_id AND cat.id = cc.category_id
                WHERE cc.plan_id = :plan
                ORDER BY c.code
                """).param("plan", planId).query(this::course).list();
    }

    private Course course(ResultSet row, int index) throws SQLException {
        var hours = new Hours(row.getBigDecimal("total_hours"), row.getBigDecimal("in_class_hours"),
                row.getBigDecimal("out_class_hours"), row.getBigDecimal("computer_hours"),
                row.getBigDecimal("lab_hours"));
        var location = new Location(row.getObject("source_page", Integer.class), row.getObject("source_table", Integer.class),
                row.getObject("source_row", Integer.class));
        return new Course(row.getString("code"), row.getString("course_name_snapshot"), row.getBigDecimal("credits"),
                row.getString("suggested_term_code"), row.getString("category_name"), row.getString("course_nature"),
                hours, location);
    }
}
