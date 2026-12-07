package com.dhu.courseselection.campus.academic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TeachingTaskIntegrationTest {
    private static final String API = "/api/v1/admin/academic/teaching/tasks";
    private static final SimpleGrantedAuthority WRITE = new SimpleGrantedAuthority("academic:write");

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcClient jdbc;

    @Test
    void savesAndReusesADraftWithMultipleClassesAndMeetingSegments() throws Exception {
        prerequisite("TT-FLOW");
        var body = draft("TT-FLOW", "TT-C01", "000031");
        var result = save(body).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.draft.task.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.draft.classes[0].id").isNumber())
                .andExpect(jsonPath("$.data.draft.classes[0].section.selectionNo").value("000031"))
                .andExpect(jsonPath("$.data.draft.classes[0].section.teacherCodes[0]").value("TT-FLOW-TCHR"))
                .andExpect(jsonPath("$.data.draft.classes[0].section.majorCodes[0]").value("TT-FLOW-MAJOR"))
                .andExpect(jsonPath("$.data.draft.classes[0].section.meetings[0].weekPattern").value("ODD"))
                .andExpect(jsonPath("$.data.draft.classes[0].section.meetings[1].dayOfWeek").value(4))
                .andExpect(jsonPath("$.data.draft.classes[0].section.meetings[1].periods[1]").value(13))
                .andExpect(jsonPath("$.data.draft.classes[1].section.meetings").isEmpty()).andReturn();
        long id = json.readTree(result.getResponse().getContentAsByteArray()).at("/data/draft/task/id").asLong();

        var classes = body.withArray("classes");
        classes.add(classes.remove(0));
        var meetings = ((ObjectNode) classes.get(1)).withArray("meetings");
        meetings.add(meetings.remove(0));
        ((ObjectNode) body.get("source")).put("fetchedAt", "2026-12-03T06:22:00Z");
        save(body).andExpect(status().isOk()).andExpect(jsonPath("$.data.reused").value(true))
                .andExpect(jsonPath("$.data.draft.task.id").value(id))
                .andExpect(jsonPath("$.data.draft.source.fetchedAt").value("2026-12-02T06:22:00Z"));

        mvc.perform(get(API).param("termCode", "tt-flow").param("courseCode", "tt-c01").with(jwt().authorities(WRITE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(id));
        mvc.perform(get(API + "/" + id).with(jwt().authorities(WRITE))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.task.departmentCode").value("TT-FLOW-DEP"));
        assertThat(jdbc.sql("""
                SELECT COUNT(*) FROM audit_log WHERE action = 'TEACHING_TASK_DRAFT_CREATE' AND resource = :id
                """).param("id", "teaching/tasks/" + id).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void rejectsChangedOrConflictingTasksAndRollsBackInvalidTeacherReferences() throws Exception {
        prerequisite("TT-CONFLICT");
        var existing = draft("TT-CONFLICT", "TT-C02", "000032");
        save(existing).andExpect(status().isCreated());
        ((ObjectNode) existing.at("/classes/0")).put("capacity", 90);
        save(existing).andExpect(status().isConflict());
        save(draft("TT-CONFLICT", "TT-C03", "000032")).andExpect(status().isConflict());

        var invalid = draft("TT-CONFLICT", "TT-ROLLBACK", "000033");
        ((ObjectNode) invalid.at("/classes/0")).putArray("teacherCodes").add("UNKNOWN-TEACHER");
        save(invalid).andExpect(status().isBadRequest());
        assertThat(jdbc.sql("SELECT COUNT(*) FROM course WHERE code IN ('TT-C03', 'TT-ROLLBACK')")
                .query(Integer.class).single()).isZero();
        mvc.perform(get(API).param("termCode", "TT-CONFLICT").with(jwt().authorities(WRITE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1));
    }

    @Test
    void validatesCapacityScheduleAndPermissionsBeforeSaving() throws Exception {
        var body = draft("TT-MISSING", "TT-C04", "000034");
        mvc.perform(post(API).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body)))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(API).with(jwt().authorities(new SimpleGrantedAuthority("academic:read")))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body)))
                .andExpect(status().isForbidden());
        save(body).andExpect(status().isBadRequest());
        prerequisite("TT-MISSING");

        var section = (ObjectNode) body.at("/classes/0");
        section.put("capacity", 12.5);
        save(body).andExpect(status().isBadRequest());
        section.put("capacity", 10);
        save(body).andExpect(status().isBadRequest());
        section.put("capacity", 80);
        ((ObjectNode) body.at("/classes/0/meetings/0")).put("firstWeek", 2).put("lastWeek", 2);
        save(body).andExpect(status().isBadRequest());
        mvc.perform(get(API).param("termCode", "TT-MISSING").param("page", "wrong")
                .with(jwt().authorities(WRITE))).andExpect(status().isBadRequest());
    }

    private void prerequisite(String prefix) {
        jdbc.sql("""
                INSERT INTO academic_term (code, name, starts_on, ends_on)
                VALUES (:code, 'Teaching demo term', '2026-09-01', '2027-01-22')
                """).param("code", prefix).update();
        jdbc.sql("INSERT INTO department (code, name) VALUES (:code, 'Demo department')")
                .param("code", prefix + "-DEP").update();
        jdbc.sql("""
                INSERT INTO teacher (code, name, department_id)
                SELECT :code, 'Demo teacher', id FROM department WHERE code = :department
                """).param("code", prefix + "-TCHR").param("department", prefix + "-DEP").update();
        jdbc.sql("""
                INSERT INTO major (code, name, department_id)
                SELECT :code, 'Demo major', id FROM department WHERE code = :department
                """).param("code", prefix + "-MAJOR").param("department", prefix + "-DEP").update();
    }

    private ObjectNode draft(String suffix, String course, String selection) throws Exception {
        return (ObjectNode) json.readTree("""
                {"termCode":"%s","courseCode":"%s","courseName":"演示课程","departmentCode":"%s-DEP",
                  "source":{"sourceId":"dhu-public-query-export","sourceUrl":"https://jwgl.dhu.edu.cn/dhu/PublicQuery/toPage",
                    "fetchedAt":"2026-12-02T14:22:00+08:00","contentHash":"%s","parserVersion":"t08-3",
                    "rawFileId":"dhu/offerings.html"},
                  "classes":[{"selectionNo":"%s","classNo":"1","capacity":80,"appliedCount":24,"enrolledCount":29,
                    "majorPriority":"方向说明","teacherCodes":["%s-TCHR"],"majorCodes":["%s-MAJOR"],
                    "sourceLocation":{"table":1,"row":2},"meetings":[
                      {"firstWeek":1,"lastWeek":16,"weekPattern":"ODD","dayOfWeek":1,"periods":[5,7],"room":"测试101"},
                      {"firstWeek":4,"lastWeek":14,"weekPattern":"ALL","dayOfWeek":4,"periods":[12,13]}
                    ]},{"classNo":"2","capacity":45,"meetings":[]}]
                }
                """.formatted(suffix, course, suffix, "a".repeat(64), selection, suffix, suffix));
    }

    private ResultActions save(ObjectNode body) throws Exception {
        return mvc.perform(post(API).with(jwt().authorities(WRITE)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(body)));
    }
}
