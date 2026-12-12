package com.dhu.courseselection.campus.academic;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AcademicExtrasIntegrationTest {
    private static final String PUBLISH = "/api/v1/admin/academic/notices";
    private static final String NOTICES = "/api/v1/notices";
    private static final String TEXTBOOKS = "/api/v1/textbooks/me";
    private static final String REPORT = "/api/v1/admin/academic/statistics";
    private static final SimpleGrantedAuthority ADMIN = new SimpleGrantedAuthority("ROLE_ADMIN");
    private static final SimpleGrantedAuthority READ = new SimpleGrantedAuthority("academic:read");
    private static final SimpleGrantedAuthority WRITE = new SimpleGrantedAuthority("academic:write");
    private static final SimpleGrantedAuthority TEACHER = new SimpleGrantedAuthority("ROLE_TEACHER");

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @MockitoBean TimetableEnrollmentClient enrollments;

    @Test
    void publishesAnAuditedNoticeOnceAndShowsItToStudentsAndTeachers() throws Exception {
        newTerm("T23-NOTICES");
        String notice = """
                {"termCode":"T23-NOTICES","requestId":"512b92ea-fb1b-453e-b34e-b6420c8a1a53",
                 "title":"Synthetic notice","body":"Synthetic content"}
                """;
        mvc.perform(post(PUBLISH).with(jwt().authorities(TEACHER, WRITE))
                        .contentType(MediaType.APPLICATION_JSON).content(notice))
                .andExpect(status().isForbidden());
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post(PUBLISH).with(jwt().authorities(ADMIN, WRITE))
                            .contentType(MediaType.APPLICATION_JSON).content(notice))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.title").value("Synthetic notice"));
        }
        mvc.perform(post(PUBLISH).with(jwt().authorities(ADMIN, WRITE)).contentType(MediaType.APPLICATION_JSON)
                        .content(notice.replace("Synthetic content", "Different content")))
                .andExpect(status().isConflict());
        mvc.perform(get(NOTICES)).andExpect(status().isUnauthorized());
        mvc.perform(get(NOTICES).param("termCode", "T23-NOTICES").with(student("student-fixture")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].body").value("Synthetic content"));
        mvc.perform(get(NOTICES).param("termCode", "T23-NOTICES").with(jwt().authorities(TEACHER)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1));
        assertThat(jdbc.sql("""
                SELECT COUNT(*) FROM audit_log WHERE action = 'ACADEMIC_NOTICE_PUBLISH'
                """).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void readsOnlyIndividualConfirmedClassesAndExportsOnlyCourseTotals() throws Exception {
        newTerm("T23-REPORT");
        newStudent("synthetic-t23-one");
        newStudent("synthetic-t23-two");
        jdbc.sql("INSERT INTO course (code, name) VALUES ('T23-COURSE', :name)")
                .param("name", "=Synthetic Course, \"Quoted\"").update();
        jdbc.sql("INSERT INTO department (code, name) VALUES ('T23-DEP', 'Synthetic department')").update();
        jdbc.sql("""
                INSERT INTO teaching_task (term_id, course_id, department_id, course_name_snapshot, fingerprint)
                SELECT t.id, c.id, d.id, c.name, :hash FROM academic_term t, course c, department d
                WHERE t.code = 'T23-REPORT' AND c.code = 'T23-COURSE' AND d.code = 'T23-DEP'
                """).param("hash", "8".repeat(64)).update();
        for (String no : List.of("T23-ONE", "T23-TWO")) {
            jdbc.sql("""
                    INSERT INTO teaching_class (task_id, term_id, selection_no, class_no, capacity)
                    SELECT t.id, t.term_id, :no, :no, 40
                    FROM teaching_task t JOIN academic_term a ON t.term_id = a.id WHERE a.code = 'T23-REPORT'
                    """).param("no", no).update();
        }
        long id = classId("T23-ONE");
        long forbidden = classId("T23-TWO");
        var first = student("synthetic-t23-one");
        when(enrollments.configured()).thenReturn(true);
        when(enrollments.confirmedClasses("token")).thenReturn(List.of(id));
        mvc.perform(put(TEXTBOOKS + "/" + forbidden).with(first).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"wantsTextbook\":true}")).andExpect(status().isForbidden());
        for (boolean wants : List.of(false, true, true)) {
            mvc.perform(put(TEXTBOOKS + "/" + id).with(first).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"wantsTextbook\":" + wants + "}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.wantsTextbook").value(wants));
        }
        mvc.perform(get(TEXTBOOKS).param("termCode", "T23-REPORT").with(first))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].teachingClassId").value(id))
                .andExpect(jsonPath("$.data[0].wantsTextbook").value(true));
        mvc.perform(get(TEXTBOOKS).param("termCode", "T23-REPORT").with(student("synthetic-t23-two")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].wantsTextbook").doesNotExist());
        mvc.perform(get(REPORT).param("termCode", "T23-REPORT").with(jwt().authorities(TEACHER, READ)))
                .andExpect(status().isForbidden());
        mvc.perform(get(REPORT).param("termCode", "T23-REPORT").with(jwt().authorities(ADMIN, READ)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].sections").value(2))
                .andExpect(jsonPath("$.data.items[0].plannedCapacity").value(80))
                .andExpect(jsonPath("$.data.items[0].importedEnrolled").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].requestedTextbooks").value(1));
        mvc.perform(get(REPORT + "/export").param("termCode", "T23-REPORT").with(jwt().authorities(ADMIN, READ)))
                .andExpect(status().isOk()).andExpect(header().string("Content-Type", containsString("text/csv")))
                .andExpect(content().string(containsString("\"'=Synthetic Course, \"\"Quoted\"\"\",2,80,,1")));
        when(enrollments.configured()).thenReturn(false);
        mvc.perform(get(TEXTBOOKS).param("termCode", "T23-REPORT").with(first))
                .andExpect(status().isServiceUnavailable());
    }

    private void newTerm(String code) {
        jdbc.sql("""
                INSERT INTO academic_term (code, name, starts_on, ends_on)
                VALUES (:code, 'Synthetic term', '2026-09-01', '2027-01-01')
                """).param("code", code).update();
    }

    private void newStudent(String username) {
        jdbc.sql("INSERT INTO app_user (username, password_hash, display_name) VALUES (:name, 'fixture', 'Synthetic')")
                .param("name", username).update();
        jdbc.sql("""
                INSERT INTO app_user_role (user_id, role_id)
                SELECT u.id, r.id FROM app_user u CROSS JOIN app_role r WHERE u.username = :name AND r.code = 'STUDENT'
                """).param("name", username).update();
    }

    private long classId(String selectionNo) {
        return jdbc.sql("SELECT id FROM teaching_class WHERE selection_no = :no")
                .param("no", selectionNo).query(Long.class).single();
    }

    private static JwtRequestPostProcessor student(String name) {
        return jwt().jwt(builder -> builder.subject(name)).authorities(
                new SimpleGrantedAuthority("ROLE_STUDENT"), new SimpleGrantedAuthority("enrollment:read"));
    }
}
