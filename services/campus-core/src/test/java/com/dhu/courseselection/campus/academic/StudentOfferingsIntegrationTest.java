package com.dhu.courseselection.campus.academic;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class StudentOfferingsIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired CourseCatalogService catalog;

    @Test
    void readsOnlyStudentCatalogDataAndPreservesBusinessCodes() throws Exception {
        jdbc.sql("""
                INSERT INTO academic_term (code, name, starts_on, ends_on)
                VALUES ('STUDENT-BROWSE', 'Synthetic term', '2026-09-01', '2027-01-01')
                """).update();
        jdbc.sql("INSERT INTO department (code, name) VALUES ('BROWSE-DEP', 'Synthetic department')").update();
        jdbc.sql("INSERT INTO course (code, name) VALUES ('000123', 'Synthetic course')").update();
        jdbc.sql("""
                INSERT INTO teaching_task (term_id, course_id, department_id, course_name_snapshot, fingerprint)
                SELECT t.id, c.id, d.id, c.name, :hash FROM academic_term t, course c, department d
                WHERE t.code = 'STUDENT-BROWSE' AND c.code = '000123' AND d.code = 'BROWSE-DEP'
                """).param("hash", "a".repeat(64)).update();
        jdbc.sql("""
                INSERT INTO teaching_class (task_id, term_id, selection_no, class_no, capacity)
                SELECT t.id, t.term_id, '000001', '01', 36
                FROM teaching_task t JOIN academic_term a ON a.id = t.term_id WHERE a.code = 'STUDENT-BROWSE'
                """).update();
        var student = jwt().authorities(new SimpleGrantedAuthority("ROLE_STUDENT"),
                new SimpleGrantedAuthority("enrollment:read"));
        mvc.perform(get("/api/v1/courses").param("termCode", "STUDENT-BROWSE"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/courses").param("termCode", "STUDENT-BROWSE")
                        .with(jwt().authorities(new SimpleGrantedAuthority("enrollment:read"))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/courses").param("termCode", "STUDENT-BROWSE")
                        .param("keyword", "00012").with(student))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].courseCode").value("000123"))
                .andExpect(jsonPath("$.data.items[0].source").doesNotExist());
        mvc.perform(get("/api/v1/teaching-classes").param("termCode", "STUDENT-BROWSE")
                        .param("courseCode", "000123").with(student))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].teachingClassId").isNumber())
                .andExpect(jsonPath("$.data.items[0].selectionNo").value("000001"));
        mvc.perform(get("/api/v1/courses").param("termCode", "STUDENT-BROWSE").param("size", "101").with(student))
                .andExpect(status().isBadRequest());
    }

    @Test
    void readsTheCurrentCatalogAndRestoresThePreviousCatalogAfterRollback() throws Exception {
        jdbc.sql("""
                INSERT INTO academic_term (code, name, starts_on, ends_on)
                VALUES ('BROWSE-ROLLBACK', 'Synthetic term', '2026-09-01', '2027-01-01')
                """).update();
        var source = new CurriculumPlan.Source("manual-csv", "urn:dhu:manual-csv:" + "a".repeat(64),
                "2026-12-08T00:00:00Z", "a".repeat(64), "demo-v1", "demo/rollback.csv");
        long original = saveCatalog(source, "BROWSE-OLD");
        long latest = saveCatalog(source, "BROWSE-NEW");
        var student = jwt().authorities(new SimpleGrantedAuthority("ROLE_STUDENT"),
                new SimpleGrantedAuthority("enrollment:read"));

        var courses = get("/api/v1/courses").param("termCode", "BROWSE-ROLLBACK").with(student);
        mvc.perform(courses).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].courseCode").value("BROWSE-NEW"));
        catalog.rollback(latest, "synthetic-admin");
        mvc.perform(courses).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].courseCode").value("BROWSE-OLD"));
        catalog.rollback(original, "synthetic-admin");
        mvc.perform(courses).andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
    }

    private long saveCatalog(CurriculumPlan.Source source, String code) {
        var course = new CourseCatalogService.Course(code, "Synthetic course", BigDecimal.ONE, "Demo", null);
        return catalog.save(new CourseCatalogService.ImportRequest("BROWSE-ROLLBACK", source, List.of(course)),
                "synthetic-admin").batchId();
    }
}
