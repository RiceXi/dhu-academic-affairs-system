package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.api.PageResponse;
import com.dhu.courseselection.common.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@RestController
@PreAuthorize("hasRole('STUDENT') and hasAuthority('enrollment:read')")
@SecurityRequirement(name = "bearerAuth")
class StudentOfferingsController {
    private static final String MATCHING_COURSES = """
            WITH candidates AS (
                SELECT e.course_code, e.course_name, e.credits, e.department_name,
                    b.id AS batch_id, 0 AS task_id
                FROM course_catalog_entry e JOIN course_catalog_batch b ON b.id = e.batch_id
                WHERE b.id = (
                    SELECT id FROM course_catalog_batch WHERE term_id = :term AND rolled_back_at IS NULL
                    ORDER BY id DESC LIMIT 1
                )
                UNION ALL
                SELECT c.code, t.course_name_snapshot, NULL, d.name, 0, t.id
                FROM teaching_task t JOIN course c ON c.id = t.course_id
                JOIN department d ON d.id = t.department_id
                WHERE t.term_id = :term
            ), ranked AS (
                SELECT course_code, course_name, credits, department_name,
                    ROW_NUMBER() OVER (PARTITION BY course_code ORDER BY batch_id DESC, task_id DESC) AS row_rank
                FROM candidates
            )
            """;
    private static final String COURSE_FILTER = """
            FROM ranked WHERE row_rank = 1 AND (
                :keyword = '' OR LOCATE(LOWER(:keyword), LOWER(course_code)) > 0
                OR LOCATE(LOWER(:keyword), LOWER(course_name)) > 0
            )
            """;
    private static final String MATCHING_CLASSES = """
            FROM teaching_class s JOIN teaching_task t ON t.id = s.task_id
            JOIN course c ON c.id = t.course_id JOIN department d ON d.id = t.department_id
            WHERE s.term_id = :term AND c.code = :course
            """;
    private final JdbcClient jdbc;

    StudentOfferingsController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/api/v1/terms")
    @Operation(summary = "列出学生可查询的有效学期")
    public ApiResponse<List<Term>> terms() {
        return ok(jdbc.sql("""
                SELECT id, code, name, starts_on, ends_on FROM academic_term
                WHERE active = true ORDER BY starts_on DESC, id DESC
                """).query((row, index) -> new Term(row.getLong("id"), row.getString("code"),
                row.getString("name"), row.getObject("starts_on", LocalDate.class),
                row.getObject("ends_on", LocalDate.class))).list());
    }

    @GetMapping("/api/v1/courses")
    @Operation(summary = "按学期和课程名称或编号查询开课目录")
    @Transactional(readOnly = true)
    public ApiResponse<PageResponse<Offering>> courses(@RequestParam String termCode,
            @RequestParam(defaultValue = "") String keyword, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        validate(page, size, keyword.length());
        long term = activeTerm(termCode);
        String search = keyword.trim();
        long total = jdbc.sql(MATCHING_COURSES + "SELECT COUNT(*) " + COURSE_FILTER)
                .param("term", term).param("keyword", search).query(Long.class).single();
        var courses = jdbc.sql(MATCHING_COURSES + "SELECT * " + COURSE_FILTER
                + " ORDER BY course_code LIMIT :size OFFSET :offset")
                .param("term", term).param("keyword", search).param("size", size).param("offset", (page - 1L) * size)
                .query((row, index) -> new Offering(row.getString("course_code"), row.getString("course_name"),
                        row.getBigDecimal("credits"), row.getString("department_name"))).list();
        return ok(new PageResponse<>(courses, total, page, size));
    }

    @GetMapping("/api/v1/teaching-classes")
    @Operation(summary = "按学期和课程编号查询教学班")
    @Transactional(readOnly = true)
    public ApiResponse<PageResponse<Section>> classes(@RequestParam String termCode,
            @RequestParam String courseCode, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        validate(page, size, courseCode.length());
        if (courseCode.isBlank() || courseCode.length() > 64) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "课程编号不正确");
        }
        long term = activeTerm(termCode);
        long total = jdbc.sql("SELECT COUNT(*) " + MATCHING_CLASSES)
                .param("term", term).param("course", courseCode).query(Long.class).single();
        var classes = jdbc.sql("SELECT s.id, s.selection_no, s.class_no, s.capacity, d.name AS department "
                + MATCHING_CLASSES + " ORDER BY s.id LIMIT :size OFFSET :offset")
                .param("term", term).param("course", courseCode).param("size", size).param("offset", (page - 1L) * size)
                .query((row, index) -> new Section(row.getLong("id"), row.getString("selection_no"),
                        row.getString("class_no"), row.getInt("capacity"), row.getString("department"))).list();
        return ok(new PageResponse<>(classes, total, page, size));
    }

    private long activeTerm(String code) {
        return jdbc.sql("SELECT id FROM academic_term WHERE code = :code AND active = true")
                .param("code", code).query(Long.class).optional()
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "学期不存在或不可查询"));
    }

    private static void validate(int page, int size, int length) {
        if (page < 1 || size < 1 || size > 100 || length > 100) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "分页或查询条件不正确");
        }
    }

    private static <T> ApiResponse<T> ok(T value) {
        return ApiResponse.success(value, TraceIdFilter.currentTraceId());
    }

    record Term(long id, String code, String name, LocalDate startsOn, LocalDate endsOn) {}
    record Offering(String courseCode, String courseName, BigDecimal credits, String department) {}
    record Section(long teachingClassId, String selectionNo, String classNo, int capacity, String department) {}
}
