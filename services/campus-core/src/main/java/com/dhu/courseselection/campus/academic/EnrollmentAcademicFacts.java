package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.campus.identity.IdentityDirectory;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

@Service
class EnrollmentAcademicFacts {
    private final JdbcClient jdbc;
    private final IdentityDirectory identities;
    private final SchedulingStore schedules;
    private final CoursePrerequisites prerequisites;
    private final CurriculumPlanStore curricula;

    EnrollmentAcademicFacts(JdbcClient jdbc, IdentityDirectory identities, SchedulingStore schedules,
                            CoursePrerequisites prerequisites, CurriculumPlanStore curricula) {
        this.jdbc = jdbc;
        this.identities = identities;
        this.schedules = schedules;
        this.prerequisites = prerequisites;
        this.curricula = curricula;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public StudentBinding studentBinding(String username) {
        return identities.activeAccount(username)
                .filter(account -> account.roles().contains("STUDENT"))
                .flatMap(account -> jdbc.sql("""
                        SELECT student_id FROM timetable_account WHERE user_id = :user AND student_id IS NOT NULL
                        """).param("user", account.id()).query(Long.class).optional())
                .map(StudentBinding::new)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "未找到有效账号对应的学生档案"));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ClassFacts forClass(long termId, long teachingClassId, Long studentId) {
        var section = jdbc.sql("""
                SELECT t.code AS term_code, t.active AS term_active, c.code AS course_code,
                       task.course_name_snapshot, task.status, d.code AS department_code,
                       tc.capacity, tc.major_priority
                FROM teaching_class tc
                JOIN academic_term t ON t.id = tc.term_id
                JOIN teaching_task task ON task.id = tc.task_id
                JOIN course c ON c.id = task.course_id
                JOIN department d ON d.id = task.department_id
                WHERE tc.term_id = :term AND tc.id = :classId
                """).param("term", termId).param("classId", teachingClassId)
                .query((row, index) -> new Section(row.getString("term_code"), row.getBoolean("term_active"),
                        row.getString("course_code"), row.getString("course_name_snapshot"), row.getString("status"),
                        row.getString("department_code"), row.getInt("capacity"), row.getString("major_priority")))
                .optional().orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "指定学期内不存在该教学班"));
        var majors = jdbc.sql("""
                SELECT m.code FROM teaching_class_major r JOIN major m ON m.id = r.major_id
                WHERE r.teaching_class_id = :classId ORDER BY m.code
                """).param("classId", teachingClassId).query(String.class).list();
        var student = studentId == null ? null : student(studentId);
        var curriculumCredit = student == null ? null
                : curricula.publishedCredit(student.majorCode(), student.gradeYear(), section.courseCode()).orElse(null);
        return new ClassFacts(termId, teachingClassId, section.termCode(), section.termActive(), section.courseCode(),
                section.courseName(), section.departmentCode(), section.status(), section.capacity(),
                section.majorPriority(), majors, student, publishedSchedule(termId, teachingClassId),
                prerequisites.get(section.courseCode()), curriculumCredit);
    }

    private StudentFacts student(long studentId) {
        return jdbc.sql("""
                SELECT s.active, g.grade_year, m.code AS major_code
                FROM student s JOIN class_group g ON g.id = s.class_group_id JOIN major m ON m.id = g.major_id
                WHERE s.id = :student
                """).param("student", studentId)
                .query((row, index) -> new StudentFacts(studentId, row.getBoolean("active"),
                        row.getInt("grade_year"), row.getString("major_code")))
                .optional().orElseThrow(() -> new BusinessException(ErrorCode.ENROLLMENT_ACADEMIC_DATA_UNAVAILABLE,
                        "未找到用于资格校验的学生档案"));
    }

    private PublishedSchedule publishedSchedule(long termId, long teachingClassId) {
        return schedules.latest(termId).map(publication -> {
            var slots = jdbc.sql("""
                    SELECT teaching_date, starts_at, ends_at, week_no, first_period, last_period
                    FROM schedule_entry WHERE publication_id = :publication AND teaching_class_id = :classId
                    ORDER BY teaching_date, first_period
                    """).param("publication", publication.id()).param("classId", teachingClassId)
                    .query((row, index) -> new Slot(row.getObject("teaching_date", LocalDate.class),
                            row.getObject("starts_at", LocalTime.class), row.getObject("ends_at", LocalTime.class),
                            row.getInt("week_no"), row.getInt("first_period"), row.getInt("last_period"))).list();
            return slots.isEmpty() ? null : new PublishedSchedule(publication.revision(), slots);
        }).orElse(null);
    }

    record StudentBinding(long studentId) {
    }

    record StudentFacts(long studentId, boolean active, int gradeYear, String majorCode) {
    }

    record ClassFacts(long termId, long teachingClassId, String termCode, boolean termActive, String courseCode,
                      String courseName, String departmentCode, String teachingTaskStatus, int capacity,
                      String majorPriority, List<String> targetMajorCodes, StudentFacts student,
                      PublishedSchedule publishedSchedule, CoursePrerequisites.Configuration prerequisites,
                      CurriculumPlan.PublishedCredit curriculumCredit) {
    }

    record PublishedSchedule(long revision, List<Slot> slots) {
    }

    record Slot(LocalDate date, LocalTime startsAt, LocalTime endsAt, int week, int firstPeriod, int lastPeriod) {
    }

    private record Section(String termCode, boolean termActive, String courseCode, String courseName, String status,
                           String departmentCode, int capacity, String majorPriority) {
    }
}
