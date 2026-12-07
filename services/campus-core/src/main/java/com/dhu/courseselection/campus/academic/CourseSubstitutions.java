package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.campus.audit.AuditLogService;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

@Service
class CourseSubstitutions {
    private static final Pattern COURSE_CODE = Pattern.compile("[A-Z0-9][A-Z0-9._-]{0,63}");
    private static final String TARGET = """
            SELECT cc.plan_id, cc.course_id, c.code, cc.credits
            FROM curriculum_course cc JOIN course c ON c.id = cc.course_id
            """;

    private final JdbcClient jdbc;
    private final AuditLogService audit;

    CourseSubstitutions(JdbcClient jdbc, AuditLogService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public Rule find(int gradeYear, String majorCode, String planVersion, String courseCode) {
        var target = requiredCourse(jdbc.sql(TARGET + """
                 JOIN curriculum_plan p ON p.id = cc.plan_id JOIN major m ON m.id = p.major_id
                 WHERE p.grade_year = :year AND m.code = :major AND p.plan_version = :version AND c.code = :code
                """).param("year", gradeYear).param("major", upper(majorCode))
                .param("version", upper(planVersion)).param("code", normalizedCode(courseCode)));
        return configuration(target);
    }

    @Transactional
    public Rule save(long planId, String courseCode, Change change, String actor) {
        String code = normalizedCode(courseCode);
        var alternatives = normalizedAlternatives(change.alternatives(), code);
        var target = requiredCourse(jdbc.sql(TARGET + """
                 WHERE cc.plan_id = :plan AND c.code = :code FOR UPDATE
                """).param("plan", planId).param("code", code));
        var current = configuration(target);
        String approval = change.approvalReference().strip();
        if (current.alternatives().equals(alternatives) && approval.equals(current.approvalReference())) {
            return current;
        }
        if (current.version() != change.baseVersion()) {
            throw new BusinessException(ErrorCode.CONFLICT, "替代方案已更新，请重新读取");
        }
        Map<String, Long> courseIds = catalogIds(alternatives);
        long version = current.version() + 1;
        saveHeader(target, approval, version);
        replaceCourses(target, alternatives, courseIds);
        audit.recordInCurrentTransaction("CURRICULUM_SUBSTITUTION_UPDATE", actor,
                "curriculum/plans/" + planId + "/substitutions/" + target.code());
        return new Rule(planId, target.code(), target.credits(), version, approval, alternatives);
    }

    private Target requiredCourse(JdbcClient.StatementSpec query) {
        return query.query((rs, row) -> new Target(rs.getLong("plan_id"), rs.getLong("course_id"),
                rs.getString("code"), rs.getBigDecimal("credits"))).optional()
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "指定培养方案或方案内课程不存在"));
    }

    private Rule configuration(Target target) {
        var rows = scoped("""
                SELECT r.version, r.approval_reference, a.alternative_number, c.code
                FROM curriculum_substitution r
                LEFT JOIN curriculum_substitution_course a
                    ON a.plan_id = r.plan_id AND a.required_course_id = r.required_course_id
                LEFT JOIN course c ON c.id = a.substitute_course_id
                WHERE r.plan_id = :plan AND r.required_course_id = :required
                ORDER BY a.alternative_number, c.code
                """, target).query((rs, row) -> new StoredCourse(rs.getLong("version"),
                rs.getString("approval_reference"), rs.getInt("alternative_number"), rs.getString("code"))).list();
        if (rows.isEmpty()) {
            return new Rule(target.planId(), target.code(), target.credits(), 0, null, List.of());
        }
        Map<Integer, List<String>> groups = new TreeMap<>();
        for (var row : rows) {
            if (row.code() != null) {
                groups.computeIfAbsent(row.alternativeNumber(), ignored -> new ArrayList<>()).add(row.code());
            }
        }
        var header = rows.getFirst();
        return new Rule(target.planId(), target.code(), target.credits(), header.version(),
                header.approvalReference(), groups.values().stream().map(codes -> codes.stream().sorted().toList()).toList());
    }

    private Map<String, Long> catalogIds(List<List<String>> alternatives) {
        var codes = alternatives.stream().flatMap(List::stream).distinct().toList();
        if (codes.isEmpty()) return Map.of();

        Map<String, Long> result = new HashMap<>();
        jdbc.sql("SELECT code, id FROM course WHERE code IN (:codes)").param("codes", codes)
                .query((rs, row) -> Map.entry(rs.getString("code"), rs.getLong("id"))).list()
                .forEach(course -> result.put(course.getKey(), course.getValue()));
        if (!result.keySet().containsAll(codes)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "替代课程必须已登记在课程库中");
        }
        return result;
    }

    private void saveHeader(Target target, String approval, long version) {
        String sql = version == 1 ? """
                INSERT INTO curriculum_substitution (plan_id, required_course_id, approval_reference, version)
                VALUES (:plan, :required, :approval, :version)
                """ : """
                UPDATE curriculum_substitution SET approval_reference = :approval, version = :version,
                    updated_at = CURRENT_TIMESTAMP WHERE plan_id = :plan AND required_course_id = :required
                """;
        scoped(sql, target).param("approval", approval).param("version", version).update();
    }

    private void replaceCourses(Target target, List<List<String>> alternatives, Map<String, Long> courseIds) {
        scoped("DELETE FROM curriculum_substitution_course WHERE plan_id = :plan AND required_course_id = :required",
                target).update();
        int number = 0;
        for (var alternative : alternatives) {
            number++;
            for (String code : alternative) {
                scoped("""
                        INSERT INTO curriculum_substitution_course
                            (plan_id, required_course_id, alternative_number, substitute_course_id)
                        VALUES (:plan, :required, :number, :course)
                        """, target).param("number", number).param("course", courseIds.get(code)).update();
            }
        }
    }

    private JdbcClient.StatementSpec scoped(String sql, Target target) {
        return jdbc.sql(sql).param("plan", target.planId()).param("required", target.courseId());
    }

    private static List<List<String>> normalizedAlternatives(List<List<String>> alternatives, String requiredCode) {
        var groups = new HashSet<List<String>>();
        for (var alternative : alternatives) {
            var codes = alternative.stream().map(CourseSubstitutions::normalizedCode).sorted().toList();
            if (codes.contains(requiredCode) || new HashSet<>(codes).size() != codes.size() || !groups.add(codes)) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "替代方案包含原课程或重复的课程或方案");
            }
        }
        return groups.stream().sorted(Comparator.comparing(codes -> String.join(",", codes))).toList();
    }

    private static String normalizedCode(String value) {
        String code = upper(value);
        if (!COURSE_CODE.matcher(code).matches()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "课程代码格式非法");
        }
        return code;
    }

    private static String upper(String value) {
        return value.strip().toUpperCase(Locale.ROOT);
    }

    record Change(
            @NotNull @PositiveOrZero Long baseVersion,
            @NotBlank @Size(max = 200) String approvalReference,
            @NotNull @Size(max = 20) List<@NotEmpty @Size(max = 10) List<@NotBlank @Size(max = 64) String>> alternatives
    ) {
    }

    record Rule(long planId, String requiredCourseCode, BigDecimal curriculumCredits, long version,
                String approvalReference, List<List<String>> alternatives) {
    }

    private record Target(long planId, long courseId, String code, BigDecimal credits) {
    }

    private record StoredCourse(long version, String approvalReference, int alternativeNumber, String code) {
    }
}
