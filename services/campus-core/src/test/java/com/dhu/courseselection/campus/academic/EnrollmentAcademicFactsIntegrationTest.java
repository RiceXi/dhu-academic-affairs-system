package com.dhu.courseselection.campus.academic;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class EnrollmentAcademicFactsIntegrationTest {
    private static final String API = "/api/v1/admin/academic/enrollment";
    private static final String CLASS = API + "/terms/93001/teaching-classes/93001";
    private static final SimpleGrantedAuthority ADMIN = new SimpleGrantedAuthority("ROLE_ADMIN");
    private static final SimpleGrantedAuthority READ = new SimpleGrantedAuthority("academic:read");

    @Autowired
    private MockMvc mvc;

    @Test
    @Sql(statements = {
            """
            INSERT INTO academic_term (id, code, name, starts_on, ends_on) VALUES
            (93001, 'ACADEMIC-FACTS', '演示学期', '2026-09-01', '2027-01-01'),
            (93002, 'ACADEMIC-FACTS-OTHER', '其他学期', '2027-03-01', '2027-07-01');
            """,
            "INSERT INTO department (id, code, name) VALUES (93001, 'FACTS-DEP', '演示学院')",
            "INSERT INTO major (id, code, name, department_id) VALUES (93001, 'FACTS-MAJOR', '演示专业', 93001)",
            """
            INSERT INTO class_group (id, code, name, major_id, grade_year)
            VALUES (93001, 'FACTS-GROUP', '演示班', 93001, 2026);
            """,
            "INSERT INTO student (id, code, name, class_group_id) VALUES (93001, 'FACTS-ST', '合成学生', 93001)",
            "INSERT INTO app_user (id, username, password_hash, display_name) VALUES (93001, 'facts-student', 'fixture', '演示用户')",
            "INSERT INTO app_user_role (user_id, role_id) SELECT 93001, id FROM app_role WHERE code = 'STUDENT'",
            "INSERT INTO timetable_account (user_id, student_id) VALUES (93001, 93001)",
            "INSERT INTO course (id, code, name) VALUES (93001, '000031', '演示课程')",
            "INSERT INTO course (id, code, name) VALUES (93002, 'FACTS-PREQ', '演示先修课')",
            """
            INSERT INTO curriculum_plan (id, grade_year, major_id, plan_version, status,
                source_id, source_url, fetched_at, content_hash, parser_version, raw_file_id) VALUES
                (93001, 2026, 93001, 'FACTS-V1', 'PUBLISHED', 'manual-csv', 'https://example.org/fixtures',
                 '2026-12-10T00:00:00Z', REPEAT('a', 64), 'fixture-v1', 'fixtures/curriculum.csv'),
                (93002, 2026, 93001, 'FACTS-V2', 'DRAFT', 'manual-csv', 'https://example.org/fixtures',
                 '2026-12-11T00:00:00Z', REPEAT('b', 64), 'fixture-v1', 'fixtures/curriculum.csv');
            """,
            """
            INSERT INTO curriculum_course (plan_id, course_id, course_name_snapshot, credits, suggested_term_code)
            VALUES (93001, 93001, '演示课程', 2.5, '1A'), (93002, 93001, '演示课程', 4, '1A');
            """,
            """
            INSERT INTO teaching_task (id, term_id, course_id, department_id, course_name_snapshot, fingerprint)
            VALUES (93001, 93001, 93001, 93001, '教学任务中的名称', 'fixture');
            """,
            """
            INSERT INTO teaching_class (id, task_id, term_id, selection_no, capacity, major_priority) VALUES
            (93001, 93001, 93001, 'FACTS-001', 0, '演示优先规则'), (93002, 93001, 93001, 'FACTS-002', 20, NULL);
            """,
            "INSERT INTO teaching_class_major (teaching_class_id, major_id) VALUES (93001, 93001)",
            """
            INSERT INTO schedule_publish_log (id, term_id, revision, actor, entry_count) VALUES
            (93001, 93001, 1, 'fixture', 1), (93002, 93001, 2, 'fixture', 1);
            """,
            """
            INSERT INTO schedule_entry (publication_id, teaching_class_id, week_no, teaching_date,
                first_period, last_period, starts_at, ends_at, room_code, campus_code) VALUES
            (93001, 93001, 1, '2026-09-07', 1, 2, '08:00:00', '09:30:00', 'R101', 'CAMPUS'),
            (93002, 93001, 1, '2026-09-08', 3, 4, '10:00:00', '11:30:00', 'R101', 'CAMPUS');
            """
    })
    void suppliesScopedFactsAndKeepsMissingClassAndMissingStudentDistinct() throws Exception {
        mvc.perform(get(API + "/student-binding").param("username", "facts-student")
                        .with(jwt().authorities(ADMIN, READ)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.studentId").value(93001));
        mvc.perform(get(CLASS).param("studentId", "93001").with(jwt().authorities(ADMIN, READ)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.courseCode").value("000031"))
                .andExpect(jsonPath("$.data.termCode").value("ACADEMIC-FACTS"))
                .andExpect(jsonPath("$.data.capacity").value(0))
                .andExpect(jsonPath("$.data.targetMajorCodes[0]").value("FACTS-MAJOR"))
                .andExpect(jsonPath("$.data.prerequisites.version").value(0))
                .andExpect(jsonPath("$.data.prerequisites.prerequisiteCourseCodes").isEmpty())
                .andExpect(jsonPath("$.data.student.gradeYear").value(2026))
                .andExpect(jsonPath("$.data.student.majorCode").value("FACTS-MAJOR"))
                .andExpect(jsonPath("$.data.student.name").doesNotExist())
                .andExpect(jsonPath("$.data.publishedSchedule.revision").value(2))
                .andExpect(jsonPath("$.data.publishedSchedule.slots[0].date").value("2026-09-08"))
                .andExpect(jsonPath("$.data.publishedSchedule.slots[0].week").value(1))
                .andExpect(jsonPath("$.data.publishedSchedule.slots[0].firstPeriod").value(3))
                .andExpect(jsonPath("$.data.publishedSchedule.slots[0].lastPeriod").value(4))
                .andExpect(jsonPath("$.data.curriculumCredit.planId").value(93001))
                .andExpect(jsonPath("$.data.curriculumCredit.planVersion").value("FACTS-V1"))
                .andExpect(jsonPath("$.data.curriculumCredit.credits").value(2.5));
        mvc.perform(put("/api/v1/admin/academic/courses/000031/prerequisites")
                        .with(jwt().authorities(ADMIN, new SimpleGrantedAuthority("academic:write")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"baseVersion":0,"prerequisiteCourseCodes":["FACTS-PREQ"]}
                                """))
                .andExpect(status().isOk());
        mvc.perform(get(API + "/terms/93001/teaching-classes/93002").with(jwt().authorities(ADMIN, READ)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.publishedSchedule").doesNotExist())
                .andExpect(jsonPath("$.data.curriculumCredit").doesNotExist())
                .andExpect(jsonPath("$.data.prerequisites.courseCode").value("000031"))
                .andExpect(jsonPath("$.data.prerequisites.version").value(1))
                .andExpect(jsonPath("$.data.prerequisites.prerequisiteCourseCodes[0]").value("FACTS-PREQ"));
        mvc.perform(get(API + "/terms/93002/teaching-classes/93001").with(jwt().authorities(ADMIN, READ)))
                .andExpect(status().isNotFound());
        mvc.perform(get(CLASS).param("studentId", "999999").with(jwt().authorities(ADMIN, READ)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("ENROLLMENT_ACADEMIC_DATA_UNAVAILABLE"));
    }

    @Test
    void requiresAnAcademicAdministratorAndRejectsInvalidIdentifiers() throws Exception {
        mvc.perform(get(CLASS)).andExpect(status().isUnauthorized());
        mvc.perform(get(CLASS).with(jwt().authorities(READ))).andExpect(status().isForbidden());
        mvc.perform(get(CLASS).with(jwt().authorities(ADMIN))).andExpect(status().isForbidden());
        mvc.perform(get(CLASS).param("studentId", "0").with(jwt().authorities(ADMIN, READ)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COMMON_400"));
    }
}
