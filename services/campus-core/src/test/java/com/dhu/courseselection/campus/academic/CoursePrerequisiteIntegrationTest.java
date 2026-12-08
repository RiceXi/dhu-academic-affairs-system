package com.dhu.courseselection.campus.academic;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CoursePrerequisiteIntegrationTest {
    private static final String API = "/api/v1/admin/academic/courses/";
    private static final SimpleGrantedAuthority WRITE = new SimpleGrantedAuthority("academic:write");
    private static final SimpleGrantedAuthority READ = new SimpleGrantedAuthority("academic:read");

    @Autowired private JdbcClient jdbc;
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;

    @Test
    void maintainsVersionedRulesAndAuditsOnlyActualChanges() throws Exception {
        register("PRQ-010", "PRQ-020", "PRQ-030");
        read("prq-010").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.courseCode").value("PRQ-010"))
                .andExpect(jsonPath("$.data.version").value(0))
                .andExpect(jsonPath("$.data.prerequisiteCourseCodes").isEmpty());

        update("prq-010", 0, "prq-030", "prq-020").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(1))
                .andExpect(jsonPath("$.data.prerequisiteCourseCodes[0]").value("PRQ-020"))
                .andExpect(jsonPath("$.data.prerequisiteCourseCodes[1]").value("PRQ-030"));
        update("PRQ-010", 0, "PRQ-020", "PRQ-030").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(1));
        update("PRQ-010", 0, "PRQ-020").andExpect(status().isConflict());
        update("PRQ-010", 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(2))
                .andExpect(jsonPath("$.data.prerequisiteCourseCodes").isEmpty());
        assertThat(jdbc.sql("""
                SELECT COUNT(*) FROM audit_log WHERE action = 'COURSE_PREREQUISITES_UPDATE'
                    AND resource = 'academic/courses/PRQ-010/prerequisites'
                """).query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    void rejectsInvalidRequirementsAndIndirectCyclesWithNoPartialWrites() throws Exception {
        register("PRQ-A", "PRQ-B", "PRQ-C");
        update("PRQ-A", 0, "PRQ-B").andExpect(status().isOk());
        update("PRQ-B", 0, "PRQ-C").andExpect(status().isOk());
        update("PRQ-C", 0, "PRQ-A").andExpect(status().isConflict());
        update("PRQ-A", 1, "PRQ-A").andExpect(status().isBadRequest());
        update("PRQ-A", 1, "PRQ-B", "prq-b").andExpect(status().isBadRequest());
        update("PRQ-A", 1, "PRQ-UNKNOWN").andExpect(status().isBadRequest());
        read("PRQ-A").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(1))
                .andExpect(jsonPath("$.data.prerequisiteCourseCodes[0]").value("PRQ-B"));
        read("PRQ-UNKNOWN").andExpect(status().isNotFound());
        mvc.perform(get(path("PRQ-A"))).andExpect(status().isUnauthorized());
        mvc.perform(change("PRQ-A", 1).with(jwt().authorities(READ))).andExpect(status().isForbidden());
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['" + path("{courseCode}") + "'].put.responses['409']").exists());
    }

    @Test
    void serializesGraphEditsAcrossDifferentCoursesToPreventWriteSkew() throws Exception {
        register("PRQ-RACE-A", "PRQ-RACE-B");
        try (var threads = Executors.newFixedThreadPool(2)) {
            var first = threads.submit(() -> update("PRQ-RACE-A", 0, "PRQ-RACE-B").andReturn().getResponse().getStatus());
            var second = threads.submit(() -> update("PRQ-RACE-B", 0, "PRQ-RACE-A").andReturn().getResponse().getStatus());
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        }
        assertThat(jdbc.sql("""
                SELECT COUNT(*) FROM course_prerequisite r JOIN course c ON c.id = r.course_id
                WHERE c.code IN ('PRQ-RACE-A', 'PRQ-RACE-B')
                """).query(Integer.class).single()).isEqualTo(1);
    }

    private void register(String... codes) {
        for (String code : codes) {
            jdbc.sql("INSERT INTO course (code, name) VALUES (:code, '演示课程')").param("code", code).update();
        }
    }

    private ResultActions read(String code) throws Exception {
        return mvc.perform(get(path(code)).with(jwt().authorities(WRITE)));
    }

    private ResultActions update(String code, long baseVersion, String... references) throws Exception {
        return mvc.perform(change(code, baseVersion, references).with(jwt().authorities(WRITE)));
    }

    private MockHttpServletRequestBuilder change(String code, long version, String... references) {
        var body = json.createObjectNode().put("baseVersion", version);
        var courses = body.putArray("prerequisiteCourseCodes");
        for (String reference : references) {
            courses.add(reference);
        }
        return put(path(code)).contentType(MediaType.APPLICATION_JSON).content(body.toString());
    }

    private String path(String code) {
        return API + code + "/prerequisites";
    }
}
