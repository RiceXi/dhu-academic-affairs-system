package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.campus.audit.AuditLogService;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.api.PageResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;

@Service
class CourseCatalogService {
    private final JdbcClient jdbc;
    private final JdbcTemplate batches;
    private final ObjectMapper json;
    private final AuditLogService audit;

    CourseCatalogService(JdbcClient jdbc, JdbcTemplate batches, ObjectMapper json, AuditLogService audit) {
        this.jdbc = jdbc;
        this.batches = batches;
        this.json = json;
        this.audit = audit;
    }

    @Transactional
    public ImportResult save(ImportRequest request, String actor) {
        String term = request.termCode().toUpperCase(Locale.ROOT);
        var source = AcademicImportSource.normalize(request.source(), (field, reason) -> {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, field + " " + reason);
        });
        var courses = normalize(request.courses());
        String fingerprint = fingerprint(source, courses);
        long termId = jdbc.sql("SELECT id FROM academic_term WHERE code = :term FOR UPDATE")
                .param("term", term).query(Long.class).optional()
                .orElseThrow(() -> new BusinessException(ErrorCode.VALIDATION_ERROR, "学期编号不存在"));
        var existing = jdbc.sql("SELECT id FROM course_catalog_batch WHERE term_id = :term AND fingerprint = :fingerprint")
                .param("term", termId).param("fingerprint", fingerprint).query(Long.class).optional();
        if (existing.isPresent()) {
            return new ImportResult(existing.get(), term, courses.size(), true);
        }

        long id = AcademicSql.insertWithKey(jdbc.sql("""
                INSERT INTO course_catalog_batch
                    (term_id, source_id, source_url, fetched_at, content_hash, parser_version, raw_file_id,
                     fingerprint, course_count)
                VALUES (:term, :sourceId, :url, :fetchedAt, :hash, :parser, :file, :fingerprint, :count)
                """).param("term", termId).param("sourceId", source.sourceId()).param("url", source.sourceUrl())
                .param("fetchedAt", source.fetchedAt()).param("hash", source.contentHash())
                .param("parser", source.parserVersion()).param("file", source.rawFileId())
                .param("fingerprint", fingerprint).param("count", courses.size()));
        batches.batchUpdate("""
                INSERT INTO course (code, name) VALUES (?, ?) ON DUPLICATE KEY UPDATE code = code
                """, courses, 250, (statement, course) -> {
                    statement.setString(1, course.courseCode());
                    statement.setString(2, course.courseName());
                });
        batches.batchUpdate("""
                INSERT INTO course_catalog_entry
                    (batch_id, course_code, course_name, credits, department_name, source_table, source_row)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, courses, 250, (statement, course) -> {
                    statement.setLong(1, id);
                    statement.setString(2, course.courseCode());
                    statement.setString(3, course.courseName());
                    statement.setBigDecimal(4, course.credits());
                    statement.setString(5, course.department());
                    var location = course.sourceLocation();
                    statement.setObject(6, location == null ? null : location.table(), java.sql.Types.INTEGER);
                    statement.setObject(7, location == null ? null : location.row(), java.sql.Types.INTEGER);
                });
        audit.recordInCurrentTransaction("COURSE_CATALOG_IMPORT", actor, "course-catalog/batches/" + id);
        return new ImportResult(id, term, courses.size(), false);
    }

    @Transactional(readOnly = true)
    public Detail get(long id, int page, int size) {
        if (page < 1 || size < 1 || size > 100) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "页码必须大于 0，每页支持 1 到 100 条");
        }
        var metadata = jdbc.sql("""
                SELECT t.code AS term_code, b.* FROM course_catalog_batch b
                JOIN academic_term t ON t.id = b.term_id WHERE b.id = :id
                """).param("id", id).query((row, index) -> new Metadata(
                row.getString("term_code"), row.getInt("course_count"),
                new CurriculumPlan.Source(row.getString("source_id"), row.getString("source_url"),
                        row.getString("fetched_at"), row.getString("content_hash"), row.getString("parser_version"),
                        row.getString("raw_file_id")))).optional()
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "课程目录批次不存在"));
        var courses = jdbc.sql("""
                SELECT course_code, course_name, credits, department_name, source_table, source_row
                FROM course_catalog_entry WHERE batch_id = :id ORDER BY course_code LIMIT :size OFFSET :offset
                """).param("id", id).param("size", size).param("offset", (long) (page - 1) * size)
                .query((row, index) -> {
                    Integer table = row.getObject("source_table", Integer.class);
                    Integer line = row.getObject("source_row", Integer.class);
                    var location = table == null && line == null ? null : new CurriculumPlan.Location(null, table, line);
                    return new Course(row.getString("course_code"), row.getString("course_name"),
                            row.getBigDecimal("credits"), row.getString("department_name"), location);
                }).list();
        return new Detail(id, metadata.termCode(), metadata.source(),
                new PageResponse<>(courses, metadata.courseCount(), page, size));
    }

    private List<Course> normalize(List<Course> requested) {
        var normalized = new TreeMap<String, Course>();
        for (var course : requested) {
            String code = course.courseCode().toUpperCase(Locale.ROOT);
            var location = course.sourceLocation();
            if (location != null && location.page() != null) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "课程目录只接受表格和行号");
            }
            var entry = new Course(code, course.courseName().strip(),
                    course.credits().stripTrailingZeros(), course.department().strip(), location);
            if (normalized.putIfAbsent(code, entry) != null) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "导入批次有重复课程代码 " + code);
            }
        }
        return List.copyOf(normalized.values());
    }

    private String fingerprint(CurriculumPlan.Source source, List<Course> courses) {
        try {
            byte[] value = json.writeValueAsBytes(List.of(source.sourceId(), source.sourceUrl(),
                    source.contentHash(), source.parserVersion(), source.rawFileId(), courses));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException | JsonProcessingException exception) {
            throw new IllegalStateException("Cannot fingerprint course catalog", exception);
        }
    }

    @Schema(name = "CourseCatalogImportRequest")
    record ImportRequest(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]{0,39}") String termCode,
            @NotNull @Valid CurriculumPlan.Source source,
            @NotNull @Size(min = 1, max = 5000) List<@NotNull @Valid Course> courses
    ) {
    }

    @Schema(name = "CourseCatalogEntry")
    record Course(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]{0,63}") String courseCode,
            @NotBlank @Size(max = 200) String courseName,
            @NotNull @PositiveOrZero @Digits(integer = 4, fraction = 3) BigDecimal credits,
            @NotBlank @Size(max = 200) String department,
            @Valid CurriculumPlan.Location sourceLocation
    ) {
    }

    record ImportResult(long batchId, String termCode, int courseCount, boolean reused) {
    }

    record Detail(long batchId, String termCode, CurriculumPlan.Source source, PageResponse<Course> courses) {
    }

    private record Metadata(String termCode, int courseCount, CurriculumPlan.Source source) {
    }
}
