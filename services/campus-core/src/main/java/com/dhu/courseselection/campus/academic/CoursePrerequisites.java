package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.campus.audit.AuditLogService;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toList;

@Service
class CoursePrerequisites {
    static final String COURSE_CODE = "[A-Za-z0-9][A-Za-z0-9._-]{0,63}";

    private final JdbcClient jdbc;
    private final AuditLogService audit;

    CoursePrerequisites(JdbcClient jdbc, AuditLogService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Configuration get(String courseCode) {
        var course = course(courseCode);
        return new Configuration(course.code(), course.version(), directCodes(course.id()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Configuration update(String courseCode, Change change, String actor) {
        var codes = change.prerequisiteCourseCodes().stream()
                .map(code -> code.toUpperCase(Locale.ROOT)).sorted().toList();
        if (new HashSet<>(codes).size() != codes.size()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "先修课程不能重复");
        }
        // A lock on only the target course would allow concurrent edits on two courses to form a cycle.
        jdbc.sql("SELECT id FROM course_prerequisite_graph WHERE id = 1 FOR UPDATE").query(Integer.class).single();
        var course = course(courseCode);
        if (directCodes(course.id()).equals(codes)) {
            return new Configuration(course.code(), course.version(), codes);
        }
        if (course.version() != change.baseVersion()) {
            throw new BusinessException(ErrorCode.CONFLICT, "先修关系已更新，请重新读取后提交");
        }
        var prerequisiteIds = courseIds(codes);
        if (prerequisiteIds.contains(course.id())) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "课程不能以自身为先修课");
        }
        if (!prerequisiteIds.isEmpty() && reaches(course.id(), prerequisiteIds)) {
            throw new BusinessException(ErrorCode.CONFLICT, "该配置会形成循环先修关系");
        }

        jdbc.sql("DELETE FROM course_prerequisite WHERE course_id = :course").param("course", course.id()).update();
        for (long prerequisiteId : prerequisiteIds) {
            jdbc.sql("""
                    INSERT INTO course_prerequisite (course_id, prerequisite_id) VALUES (:course, :prerequisite)
                    """).param("course", course.id()).param("prerequisite", prerequisiteId).update();
        }
        long version = course.version() + 1;
        jdbc.sql("UPDATE course SET prerequisite_version = :version WHERE id = :course")
                .param("version", version).param("course", course.id()).update();
        audit.recordInCurrentTransaction("COURSE_PREREQUISITES_UPDATE", actor,
                "academic/courses/" + course.code() + "/prerequisites");
        return new Configuration(course.code(), version, codes);
    }

    private Course course(String code) {
        return jdbc.sql("SELECT id, code, prerequisite_version FROM course WHERE code = :code")
                .param("code", code.toUpperCase(Locale.ROOT))
                .query((row, index) -> new Course(row.getLong("id"), row.getString("code"),
                        row.getLong("prerequisite_version")))
                .optional().orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "课程不存在"));
    }

    private List<String> directCodes(long courseId) {
        return jdbc.sql("""
                SELECT c.code FROM course_prerequisite p JOIN course c ON c.id = p.prerequisite_id
                WHERE p.course_id = :course
                """).param("course", courseId).query(String.class).list().stream().sorted().toList();
    }

    private List<Long> courseIds(List<String> codes) {
        if (codes.isEmpty()) {
            return List.of();
        }
        var ids = jdbc.sql("SELECT id FROM course WHERE code IN (:codes)").param("codes", codes).query(Long.class).list();
        if (ids.size() != codes.size()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "先修课程必须已登记在课程库");
        }
        return ids;
    }

    private boolean reaches(long target, List<Long> startingCourses) {
        var graph = jdbc.sql("SELECT course_id, prerequisite_id FROM course_prerequisite")
                .query((row, index) -> new Edge(row.getLong("course_id"), row.getLong("prerequisite_id"))).list().stream()
                .collect(groupingBy(Edge::courseId, mapping(Edge::prerequisiteId, toList())));
        var seen = new HashSet<Long>();
        var pending = new ArrayDeque<>(startingCourses);
        while (!pending.isEmpty()) {
            long id = pending.removeFirst();
            if (id == target) {
                return true;
            }
            if (seen.add(id)) {
                pending.addAll(graph.getOrDefault(id, List.of()));
            }
        }
        return false;
    }

    record Change(@NotNull @PositiveOrZero Long baseVersion,
                  @NotNull @Size(max = 100) List<@NotNull @Pattern(regexp = COURSE_CODE) String> prerequisiteCourseCodes) {
    }

    record Configuration(String courseCode, long version, List<String> prerequisiteCourseCodes) {
    }

    private record Course(long id, String code, long version) {
    }

    private record Edge(long courseId, long prerequisiteId) {
    }
}
