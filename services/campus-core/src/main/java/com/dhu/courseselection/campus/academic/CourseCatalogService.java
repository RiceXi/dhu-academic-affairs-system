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
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.function.Consumer;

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
        String term = termCode(request.termCode());
        Consumer<Review> fail = review -> {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, review.field() + " " + review.reason());
        };
        var source = normalizeSource(request.source(), fail);
        var courses = normalize(request.courses(), fail);
        String fingerprint = fingerprint(source, courses);
        long termId = jdbc.sql("SELECT id FROM academic_term WHERE code = :term FOR UPDATE")
                .param("term", term).query(Long.class).optional()
                .orElseThrow(() -> new BusinessException(ErrorCode.VALIDATION_ERROR, "学期编号不存在"));
        var existing = jdbc.sql("""
                SELECT id, rolled_back_at FROM course_catalog_batch
                WHERE term_id = :term AND fingerprint = :fingerprint
                """).param("term", termId).param("fingerprint", fingerprint)
                .query((row, index) -> new ImportResult(row.getLong("id"), term, courses.size(), true,
                        instant(row.getTimestamp("rolled_back_at")))).optional();
        if (existing.isPresent()) {
            return existing.get();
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
        return new ImportResult(id, term, courses.size(), false, null);
    }

    @Transactional(readOnly = true)
    public PageResponse<BatchSummary> list(String termCode, int page, int size) {
        validatePage(page, size);
        String term = termCode(termCode);
        long termId = findTerm(term);
        long total = jdbc.sql("SELECT COUNT(*) FROM course_catalog_batch WHERE term_id = :term")
                .param("term", termId).query(Long.class).single();
        Long currentId = currentBatchId(termId);
        var items = jdbc.sql("""
                SELECT id, source_id, course_count, created_at, rolled_back_at FROM course_catalog_batch
                WHERE term_id = :term ORDER BY id DESC LIMIT :size OFFSET :offset
                """).param("term", termId).param("size", size).param("offset", (long) (page - 1) * size)
                .query((row, index) -> {
                    long id = row.getLong("id");
                    Instant rolledBackAt = instant(row.getTimestamp("rolled_back_at"));
                    return new BatchSummary(id, term, row.getString("source_id"), row.getInt("course_count"),
                            row.getTimestamp("created_at").toInstant(), rolledBackAt == null, rolledBackAt,
                            Long.valueOf(id).equals(currentId));
                }).list();
        return new PageResponse<>(items, total, page, size);
    }

    @Transactional(readOnly = true)
    public Preview preview(ImportRequest request, Long baseBatchId) {
        String term = termCode(request.termCode());
        findTerm(term);
        var reviews = new ArrayList<Review>();
        normalizeSource(request.source(), reviews::add);
        var courses = normalize(request.courses(), reviews::add);

        var remaining = new TreeMap<String, Course>();
        if (baseBatchId != null) {
            var base = metadata(baseBatchId);
            if (!term.equals(base.termCode())) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "对比批次必须属于同一学期");
            }
            if (reviews.isEmpty()) {
                readCourses(baseBatchId, 1, base.courseCount()).forEach(course -> remaining.put(course.courseCode(), course));
            }
        }
        if (!reviews.isEmpty()) return Preview.invalid(baseBatchId, reviews);

        var added = new ArrayList<Course>();
        var modified = new ArrayList<Change>();
        int unchanged = 0;
        for (Course course : courses) {
            var previous = remaining.remove(course.courseCode());
            if (previous == null) {
                added.add(course);
            } else if (previous.courseName().equals(course.courseName())
                    && previous.credits().compareTo(course.credits()) == 0
                    && previous.department().equals(course.department())) {
                unchanged++;
            } else {
                modified.add(new Change(previous, course));
            }
        }
        return new Preview(baseBatchId, added, modified, List.copyOf(remaining.values()), unchanged, List.of());
    }

    @Transactional(readOnly = true)
    public Detail get(long id, int page, int size) {
        validatePage(page, size);
        var metadata = metadata(id);
        Long currentId = currentBatchId(metadata.termId());
        return new Detail(id, metadata.termCode(), metadata.source(),
                new PageResponse<>(readCourses(id, page, size), metadata.courseCount(), page, size),
                metadata.rolledBackAt() == null, metadata.rolledBackAt(), Long.valueOf(id).equals(currentId));
    }

    @Transactional
    public RollbackResult rollback(long id, String actor) {
        long termId = metadata(id).termId();
        // Imports and rollbacks for the same term take this lock before writing catalog rows.
        jdbc.sql("SELECT id FROM academic_term WHERE id = :term FOR UPDATE").param("term", termId)
                .query(Long.class).single();
        int updated = jdbc.sql("""
                UPDATE course_catalog_batch SET rolled_back_at = CURRENT_TIMESTAMP
                WHERE id = :id AND rolled_back_at IS NULL
                """).param("id", id).update();
        if (updated == 1) {
            audit.recordInCurrentTransaction("COURSE_CATALOG_ROLLBACK", actor, "course-catalog/batches/" + id);
        }
        var rolledBackAt = jdbc.sql("SELECT rolled_back_at FROM course_catalog_batch WHERE id = :id FOR UPDATE")
                .param("id", id).query((row, index) -> row.getTimestamp("rolled_back_at").toInstant()).single();
        // A locking read also sees imports committed while this transaction waited for the term lock.
        var currentId = jdbc.sql("""
                SELECT id FROM course_catalog_batch WHERE term_id = :term AND rolled_back_at IS NULL
                ORDER BY id DESC LIMIT 1 FOR UPDATE
                """).param("term", termId).query(Long.class).optional().orElse(null);
        return new RollbackResult(id, rolledBackAt, currentId, updated == 0);
    }

    private Long currentBatchId(long termId) {
        return jdbc.sql("""
                SELECT id FROM course_catalog_batch WHERE term_id = :term AND rolled_back_at IS NULL
                ORDER BY id DESC LIMIT 1
                """).param("term", termId).query(Long.class).optional().orElse(null);
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    private Metadata metadata(long id) {
        return jdbc.sql("""
                SELECT t.code AS term_code, b.* FROM course_catalog_batch b
                JOIN academic_term t ON t.id = b.term_id WHERE b.id = :id
                """).param("id", id).query((row, index) -> new Metadata(
                row.getLong("term_id"), row.getString("term_code"), row.getInt("course_count"),
                new CurriculumPlan.Source(row.getString("source_id"), row.getString("source_url"),
                        row.getString("fetched_at"), row.getString("content_hash"), row.getString("parser_version"),
                        row.getString("raw_file_id")), instant(row.getTimestamp("rolled_back_at")))).optional()
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "课程目录批次不存在"));
    }

    private List<Course> readCourses(long id, int page, int size) {
        return jdbc.sql("""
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
    }

    private static void validatePage(int page, int size) {
        if (page < 1 || size < 1 || size > 100) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "页码必须大于 0，每页支持 1 到 100 条");
        }
    }

    private static String termCode(String value) {
        if (!value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,39}")) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "学期编号格式不正确");
        }
        return value.toUpperCase(Locale.ROOT);
    }

    private long findTerm(String term) {
        return jdbc.sql("SELECT id FROM academic_term WHERE code = :term").param("term", term)
                .query(Long.class).optional()
                .orElseThrow(() -> new BusinessException(ErrorCode.VALIDATION_ERROR, "学期编号不存在"));
    }

    private static CurriculumPlan.Source normalizeSource(CurriculumPlan.Source source, Consumer<Review> review) {
        return AcademicImportSource.normalize(source, (field, reason) -> review.accept(new Review(field, reason, null)));
    }

    private static List<Course> normalize(List<Course> requested, Consumer<Review> review) {
        var normalized = new TreeMap<String, Course>();
        for (int index = 0; index < requested.size(); index++) {
            var course = requested.get(index);
            String code = course.courseCode().toUpperCase(Locale.ROOT);
            var location = course.sourceLocation();
            String field = "courses[" + index + "]";
            if (location != null && location.page() != null) {
                review.accept(new Review(field + ".sourceLocation.page", "UNSUPPORTED_PAGE", location));
            }
            var entry = new Course(code, course.courseName().strip(),
                    course.credits().stripTrailingZeros(), course.department().strip(), location);
            if (normalized.putIfAbsent(code, entry) != null) {
                review.accept(new Review(field + ".courseCode", "DUPLICATE_COURSE_CODE", location));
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

    record ImportResult(long batchId, String termCode, int courseCount, boolean reused, Instant rolledBackAt) {
    }

    record Detail(long batchId, String termCode, CurriculumPlan.Source source, PageResponse<Course> courses,
                  boolean rollbackSupported, Instant rolledBackAt, boolean current) {
    }

    record BatchSummary(long batchId, String termCode, String sourceId, int courseCount, Instant createdAt,
                        boolean rollbackSupported, Instant rolledBackAt, boolean current) {
    }

    record RollbackResult(long batchId, Instant rolledBackAt, Long currentBatchId, boolean alreadyRolledBack) {
    }

    record Review(String field, String reason, CurriculumPlan.Location sourceLocation) {
    }

    record Change(Course before, Course after) {
    }

    record Preview(Long baseBatchId, List<Course> added, List<Change> modified, List<Course> missing,
                   int unchanged, List<Review> reviewItems) {
        static Preview invalid(Long baseBatchId, List<Review> reviews) {
            return new Preview(baseBatchId, List.of(), List.of(), List.of(), 0, List.copyOf(reviews));
        }
    }

    private record Metadata(long termId, String termCode, int courseCount, CurriculumPlan.Source source,
                            Instant rolledBackAt) {
    }
}
