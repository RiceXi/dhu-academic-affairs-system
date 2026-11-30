package com.dhu.courseselection.campus.academic;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AcademicDataIntegrationTest {

    private static final String API = "/api/v1/admin/academic/";
    private static final SimpleGrantedAuthority ACADEMIC_WRITE = new SimpleGrantedAuthority("academic:write");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Test
    void administersAllSixResourceTypes() throws Exception {
        create("terms", "DEMO-2026-1", Map.of("startsOn", "2026-09-01", "endsOn", "2027-01-22"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.startsOn").value("2026-09-01"));
        long department = createdId(create("departments", "DEMO-DEP", Map.of()));
        long major = createdId(create("majors", "DEMO-MAJOR", Map.of("parentId", department)));
        long group = createdId(create("class-groups", "DEMO-GROUP", Map.of("parentId", major, "gradeYear", 2026)));
        long student = createdId(create("students", "DEMO-STU", Map.of("parentId", group)));
        createdId(create("teachers", "DEMO-TCHR", Map.of("parentId", department)));

        mvc.perform(get(API + "students/" + student).with(jwt().authorities(ACADEMIC_WRITE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.code").value("DEMO-STU"))
                .andExpect(jsonPath("$.data.parentId").value(group));
        mvc.perform(get(API + "teachers").param("code", "demo-tchr").param("size", "1")
                        .with(jwt().authorities(ACADEMIC_WRITE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].code").value("DEMO-TCHR"));
    }

    @Test
    void rejectsDuplicatesAndStaleUpdatesAndAuditsSuccessfulWrites() throws Exception {
        long id = createdId(create("departments", "DEMO-UPDATE", Map.of()));
        create("departments", "DEMO-UPDATE", Map.of()).andExpect(status().isConflict());

        String body = json.writeValueAsString(Map.of(
                "code", "DEMO-UPDATE", "name", "演示院系变更", "active", false, "version", 0
        ));
        mvc.perform(put(API + "departments/" + id).with(jwt().authorities(ACADEMIC_WRITE))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.active").value(false))
                .andExpect(jsonPath("$.data.version").value(1));
        mvc.perform(put(API + "departments/" + id).with(jwt().authorities(ACADEMIC_WRITE))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict());

        var response = mvc.perform(get("/api/v1/admin/audit-logs")
                        .with(jwt().authorities(new SimpleGrantedAuthority("audit:read"))))
                .andExpect(status().isOk()).andReturn().getResponse();
        var entries = json.readTree(response.getContentAsByteArray()).path("data").valueStream()
                .filter(entry -> entry.path("resource").asText().equals("departments/" + id))
                .map(entry -> entry.path("action").asText())
                .toList();
        assertThat(entries).containsExactlyInAnyOrder("ACADEMIC_UPDATE", "ACADEMIC_CREATE");
    }

    @Test
    void validatesDatesParentsPagingAndAdministrativePermissions() throws Exception {
        create("terms", "DEMO-BAD-TERM", Map.of("startsOn", "2027-01-22", "endsOn", "2026-09-01"))
                .andExpect(status().isBadRequest());
        create("students", "DEMO-BAD-STU", Map.of("parentId", 999999))
                .andExpect(status().isBadRequest());
        mvc.perform(get(API + "terms").param("page", "first").with(jwt().authorities(ACADEMIC_WRITE)))
                .andExpect(status().isBadRequest());
        mvc.perform(get(API + "students")).andExpect(status().isUnauthorized());
        mvc.perform(get(API + "students").with(jwt().authorities(new SimpleGrantedAuthority("academic:read"))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/admin/academic/{resource}'].post.security[0].bearerAuth")
                        .isArray());
    }

    private ResultActions create(String resource, String code, Map<String, ?> extra) throws Exception {
        var body = new LinkedHashMap<String, Object>();
        body.put("code", code);
        body.put("name", "演示教务记录");
        body.put("active", true);
        body.putAll(extra);
        return mvc.perform(post(API + resource).with(jwt().authorities(ACADEMIC_WRITE))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private long createdId(ResultActions result) throws Exception {
        var response = result.andExpect(status().isCreated()).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray()).at("/data/id").asLong();
    }
}
