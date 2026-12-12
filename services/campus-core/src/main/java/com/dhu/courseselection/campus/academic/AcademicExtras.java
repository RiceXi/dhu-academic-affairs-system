package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.campus.audit.AuditLogService;
import com.dhu.courseselection.campus.identity.IdentityDirectory;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.api.PageResponse;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
class AcademicExtras {
    private static final int PAGE_SIZE = 20;
    private static final String NOTICE_COLUMNS = "SELECT n.id, t.code, n.title, n.notice_body, n.published_at ";
    private static final String REPORT_FROM = """
            FROM teaching_class s JOIN teaching_task t ON t.id = s.task_id
            JOIN course c ON c.id = t.course_id
            LEFT JOIN (
                SELECT i.teaching_class_id, COUNT(*) AS requested FROM textbook_intention i
                JOIN teaching_class section ON section.id = i.teaching_class_id
                WHERE section.term_id = :term AND i.wants_textbook = TRUE GROUP BY i.teaching_class_id
            ) choices ON choices.teaching_class_id = s.id
            WHERE s.term_id = :term
            """;
    private static final String REPORT_ROWS = """
            SELECT c.code, c.name, COUNT(*) AS sections, SUM(s.capacity) AS planned_capacity,
                CASE WHEN COUNT(s.enrolled_count) = COUNT(*) THEN SUM(s.enrolled_count) END AS imported_enrolled,
                COALESCE(SUM(choices.requested), 0) AS requested_textbooks
            """ + REPORT_FROM + " GROUP BY c.code, c.name ORDER BY c.code";

    private final JdbcClient jdbc;
    private final IdentityDirectory identities;
    private final TimetableEnrollmentClient enrollments;
    private final AuditLogService audit;

    AcademicExtras(JdbcClient jdbc, IdentityDirectory identities, TimetableEnrollmentClient enrollments,
                   AuditLogService audit) {
        this.jdbc = jdbc;
        this.identities = identities;
        this.enrollments = enrollments;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public PageResponse<Notice> notices(String termCode, int page) {
        long offset = offset(page);
        String from = "FROM academic_notice n JOIN academic_term t ON t.id = n.term_id WHERE t.active = TRUE";
        if (!termCode.isBlank()) from += " AND t.code = :code";
        var count = jdbc.sql("SELECT COUNT(*) " + from);
        var rows = jdbc.sql(NOTICE_COLUMNS + from + " ORDER BY n.id DESC LIMIT :size OFFSET :offset")
                .param("size", PAGE_SIZE).param("offset", offset);
        if (!termCode.isBlank()) {
            String code = code(termCode);
            count.param("code", code);
            rows.param("code", code);
        }
        return new PageResponse<>(rows.query(this::notice).list(), count.query(Long.class).single(), page, PAGE_SIZE);
    }

    @Transactional
    public Notice publish(String termCode, UUID requestId, String title, String body, String actor) {
        String code = code(termCode);
        long term = jdbc.sql("SELECT id FROM academic_term WHERE code = :code AND active = TRUE FOR UPDATE")
                .param("code", code).query(Long.class).optional().orElseThrow(AcademicExtras::missingTerm);
        var existing = jdbc.sql(NOTICE_COLUMNS + """
                FROM academic_notice n JOIN academic_term t ON t.id = n.term_id
                WHERE n.term_id = :term AND n.request_id = :request
                """).param("term", term).param("request", requestId.toString()).query(this::notice).optional();
        if (existing.isPresent()) {
            var old = existing.get();
            if (!old.title().equals(title.strip()) || !old.body().equals(body.strip())) {
                throw new BusinessException(ErrorCode.CONFLICT, "公告请求编号已用于其他内容");
            }
            return old;
        }
        long id = AcademicSql.insertWithKey(jdbc.sql("""
                INSERT INTO academic_notice (term_id, request_id, title, notice_body)
                VALUES (:term, :request, :title, :body)
                """).param("term", term).param("request", requestId.toString())
                .param("title", title.strip()).param("body", body.strip()));
        audit.recordInCurrentTransaction("ACADEMIC_NOTICE_PUBLISH", actor, "academic-notices/" + id);
        return jdbc.sql(NOTICE_COLUMNS + "FROM academic_notice n JOIN academic_term t ON t.id = n.term_id WHERE n.id = :id")
                .param("id", id).query(this::notice).single();
    }

    public List<Textbook> textbooks(String termCode, String username, String token) {
        long user = studentId(username);
        long term = termId(termCode);
        var classes = confirmedClasses(token);
        if (classes.isEmpty()) return List.of();
        return jdbc.sql("""
                SELECT s.id, c.code, t.course_name_snapshot, s.selection_no, s.class_no, i.wants_textbook
                FROM teaching_class s JOIN teaching_task t ON t.id = s.task_id JOIN course c ON c.id = t.course_id
                LEFT JOIN textbook_intention i ON i.teaching_class_id = s.id AND i.user_id = :user
                WHERE s.term_id = :term AND s.id IN (:classes) ORDER BY c.code, s.id
                """).param("user", user).param("term", term).param("classes", classes)
                .query((row, index) -> new Textbook(row.getLong("id"), row.getString("code"),
                        row.getString("course_name_snapshot"), row.getString("selection_no"), row.getString("class_no"),
                        row.getObject("wants_textbook", Boolean.class))).list();
    }

    public void saveTextbook(long classId, boolean wants, String username, String token) {
        long user = studentId(username);
        if (!confirmedClasses(token).contains(classId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "只能登记本人已确认选课的教学班");
        }
        int saved = jdbc.sql("""
                INSERT INTO textbook_intention (user_id, teaching_class_id, wants_textbook)
                SELECT :user, s.id, :wants FROM teaching_class s JOIN academic_term t ON t.id = s.term_id
                WHERE s.id = :classId AND t.active = TRUE
                ON DUPLICATE KEY UPDATE wants_textbook = :wants
                """).param("user", user).param("classId", classId).param("wants", wants).update();
        if (saved == 0 && !jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM teaching_class s JOIN academic_term t ON t.id = s.term_id
                WHERE s.id = :classId AND t.active = TRUE)
                """).param("classId", classId).query(Boolean.class).single()) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "教学班不存在或所属学期已停用");
        }
    }

    @Transactional(readOnly = true)
    public PageResponse<Statistics> statistics(String termCode, int page) {
        long offset = offset(page);
        long term = termId(termCode);
        long total = jdbc.sql("""
                SELECT COUNT(DISTINCT t.course_id) FROM teaching_class s
                JOIN teaching_task t ON t.id = s.task_id WHERE s.term_id = :term
                """).param("term", term).query(Long.class).single();
        var rows = jdbc.sql(REPORT_ROWS + " LIMIT :size OFFSET :offset").param("term", term)
                .param("size", PAGE_SIZE).param("offset", offset).query(this::statistic).list();
        return new PageResponse<>(rows, total, page, PAGE_SIZE);
    }

    @Transactional(readOnly = true)
    public String statisticsCsv(String termCode) {
        long term = termId(termCode);
        var csv = new StringBuilder("\uFEFF课程代码,课程名称,教学班数,计划容量,导入选课人数,教材需求登记数\r\n");
        try (var rows = jdbc.sql(REPORT_ROWS).param("term", term).query(this::statistic).stream()) {
            rows.forEach(row -> csv.append(csvText(row.courseCode())).append(',')
                    .append(csvText(row.courseName())).append(',').append(row.sections()).append(',')
                    .append(row.plannedCapacity()).append(',')
                    .append(row.importedEnrolled() == null ? "" : row.importedEnrolled()).append(',')
                    .append(row.requestedTextbooks()).append("\r\n"));
        }
        return csv.toString();
    }

    private long studentId(String username) {
        return identities.activeAccount(username).filter(account -> account.roles().contains("STUDENT"))
                .map(IdentityDirectory.Account::id).orElseThrow(() -> new BusinessException(ErrorCode.FORBIDDEN));
    }

    private List<Long> confirmedClasses(String token) {
        if (!enrollments.configured()) {
            throw new BusinessException(ErrorCode.ENROLLMENT_UNAVAILABLE, "个人选课结果服务暂不可用");
        }
        return enrollments.confirmedClasses(token);
    }

    private long termId(String termCode) {
        return jdbc.sql("SELECT id FROM academic_term WHERE code = :code AND active = TRUE")
                .param("code", code(termCode)).query(Long.class).optional().orElseThrow(AcademicExtras::missingTerm);
    }

    private static String code(String value) {
        if (!value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,39}")) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "学期代码格式不正确");
        }
        return value.toUpperCase(Locale.ROOT);
    }

    private static BusinessException missingTerm() {
        return new BusinessException(ErrorCode.NOT_FOUND, "学期不存在或不可查询");
    }

    private static long offset(int page) {
        if (page < 1) throw new BusinessException(ErrorCode.VALIDATION_ERROR, "页码必须大于 0");
        return (page - 1L) * PAGE_SIZE;
    }

    private Notice notice(ResultSet row, int index) throws SQLException {
        return new Notice(row.getLong("id"), row.getString("code"), row.getString("title"),
                row.getString("notice_body"), row.getTimestamp("published_at").toInstant());
    }

    private Statistics statistic(ResultSet row, int index) throws SQLException {
        return new Statistics(row.getString("code"), row.getString("name"), row.getLong("sections"),
                row.getLong("planned_capacity"), row.getObject("imported_enrolled", Long.class),
                row.getLong("requested_textbooks"));
    }

    private static String csvText(String value) {
        String clean = value.stripLeading();
        if (!clean.isEmpty() && "=+-@＝＋－＠".indexOf(clean.charAt(0)) >= 0) value = "'" + value;
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    record Notice(long id, String termCode, String title, String body, Instant publishedAt) {}

    record Textbook(long teachingClassId, String courseCode, String courseName, String selectionNo, String classNo,
                    Boolean wantsTextbook) {}

    record Statistics(String courseCode, String courseName, long sections, long plannedCapacity,
                      Long importedEnrolled, long requestedTextbooks) {}
}
