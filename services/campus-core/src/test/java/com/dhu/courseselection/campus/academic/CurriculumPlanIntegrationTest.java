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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CurriculumPlanIntegrationTest {
    private static final String API = "/api/v1/admin/academic/curriculum/plans";
    private static final SimpleGrantedAuthority WRITE = new SimpleGrantedAuthority("academic:write");

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private TransactionTemplate transaction;
    @Autowired
    private CurriculumPlanService plans;

    @Test
    void importsDraftsAndKeepsVersionSpecificCourseSnapshots() throws Exception {
        createMajor("PLAN-FLOW");
        ObjectNode request = draft("plan-flow", "v1", "010011");
        call("/preview", request).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.added[0].courseCode").value("010011"));
        long id = created(request);

        request.withObject("/source").put("fetchedAt", "2026-12-03T06:22:00Z");
        request.withObject("/courses/0/sourceLocation").put("row", 3);
        call("", request).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reused").value(true)).andExpect(jsonPath("$.data.draft.id").value(id))
                .andExpect(jsonPath("$.data.draft.source.fetchedAt").value("2026-12-02T06:22:00Z"));

        mvc.perform(get(API + "/" + id).with(jwt().authorities(WRITE))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.courses[0].category").value("专业课"))
                .andExpect(jsonPath("$.data.courses[0].courseNature").value("REQUIRED"))
                .andExpect(jsonPath("$.data.courses[0].suggestedTerm").value("1A"))
                .andExpect(jsonPath("$.data.courses[0].hours.total").value(48))
                .andExpect(jsonPath("$.data.courses[0].sourceLocation.row").value(2));

        request.put("planVersion", "v2");
        course(request).put("courseName", "演示课程新版").put("suggestedTerm", "4B");
        created(request);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM course WHERE code = '010011'").query(Integer.class).single())
                .isEqualTo(1);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM audit_log WHERE action = 'CURRICULUM_DRAFT_CREATE' AND resource = :r")
                .param("r", "curriculum/plans/" + id).query(Integer.class).single()).isEqualTo(1);
        mvc.perform(get(API + "/" + id).with(jwt().authorities(WRITE))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.courses[0].courseName").value("演示课程"));
    }

    @Test
    void previewsConflictsAndLeavesTheStoredDraftIntact() throws Exception {
        createMajor("PLAN-CONFLICT");
        var request = draft("PLAN-CONFLICT", "V1", "CN-C1");
        request.withArray("courses").add(course(request).deepCopy().put("courseCode", "CN-C2"));
        long id = created(request);

        var replacement = request.deepCopy();
        course(replacement).put("credits", 4);
        replacement.withArray("courses").set(1, course(replacement).deepCopy().put("courseCode", "CN-C3"));
        call("/preview", replacement)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.existingPlanId").value(id))
                .andExpect(jsonPath("$.data.added[0].courseCode").value("CN-C3"))
                .andExpect(jsonPath("$.data.missing[0].courseCode").value("CN-C2"))
                .andExpect(jsonPath("$.data.modified[0].before.credits").value(3.0))
                .andExpect(jsonPath("$.data.modified[0].after.credits").value(4.0));
        call("", replacement).andExpect(status().isConflict());
        mvc.perform(get(API + "/" + id).with(jwt().authorities(WRITE))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.courses[1].courseCode").value("CN-C2"));
    }

    @Test
    void validatesSourceMajorTermAndRowErrorsAndRequiresAcademicPermission() throws Exception {
        var request = draft("PLAN-UNKNOWN", "v1", "CN-R1");
        request.withArray("courses").add(course(request).deepCopy().put("courseCode", "cn-r1")
                .put("courseNature", "待定义"));
        request.withObject("/source").put("sourceUrl", "https://example.org/path?private=demo");
        call("/preview", request).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewItems[0].reason").value("INVALID_SOURCE_URL"))
                .andExpect(jsonPath("$.data.reviewItems[1].reason").value("UNKNOWN_COURSE_NATURE"))
                .andExpect(jsonPath("$.data.reviewItems[2].sourceLocation.row").value(2))
                .andExpect(jsonPath("$.data.reviewItems[2].reason").value("DUPLICATE_PLAN_COURSE"))
                .andExpect(jsonPath("$.data.reviewItems[3].reason").value("UNKNOWN_MAJOR"));
        call("", request).andExpect(status().isBadRequest());
        course(request).put("suggestedTerm", "5A");
        call("/preview", request).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("courses[0].suggestedTerm")));
        var validBody = draft("PLAN-UNKNOWN", "v1", "CN-R1");
        var fractionalHours = validBody.deepCopy();
        course(fractionalHours).withObject("/hours").put("total", 48.5);
        call("/preview", fractionalHours).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("courses[0].hours.total")));
        mvc.perform(body("/preview", validBody)).andExpect(status().isUnauthorized());
        mvc.perform(body("", validBody).with(jwt().authorities(new SimpleGrantedAuthority("academic:read"))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['" + API + "/preview'].post.security[0].bearerAuth").isArray());
    }

    @Test
    void serializesDuplicateSubmissionsAndRollsBackPlanCourseAndAuditTogether() throws Exception {
        createMajor("PLAN-LOCK");
        var request = draft("PLAN-LOCK", "v1", "CN-LOCK");
        Callable<Integer> save = () -> call("", request).andReturn().getResponse().getStatus();
        try (var threads = Executors.newFixedThreadPool(2)) {
            var first = threads.submit(save);
            var second = threads.submit(save);
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 201);
        }

        var rollback = draft("PLAN-LOCK", "rollback", "CN-ROLLBACK");
        var draftRequest = json.treeToValue(rollback, CurriculumPlan.DraftRequest.class);
        long id = transaction.execute(status -> {
            var created = plans.save(draftRequest, "integration-test");
            status.setRollbackOnly();
            return created.draft().id();
        });
        assertThat(jdbc.sql("SELECT COUNT(*) FROM curriculum_plan WHERE id = :id")
                .param("id", id).query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM course WHERE code = 'CN-ROLLBACK'")
                .query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM audit_log WHERE resource = :r")
                .param("r", "curriculum/plans/" + id).query(Integer.class).single()).isZero();
    }

    private void createMajor(String code) {
        String department = code + "-DEP";
        jdbc.sql("INSERT INTO department (code, name) VALUES (:code, '演示学院')").param("code", department).update();
        jdbc.sql("""
                INSERT INTO major (code, name, department_id)
                SELECT :major, '演示专业', id FROM department WHERE code = :department
                """).param("major", code).param("department", department).update();
    }

    private ObjectNode draft(String major, String version, String courseCode) throws Exception {
        return (ObjectNode) json.readTree("""
                {
                  "gradeYear":2026, "majorCode":"%s", "planVersion":"%s", "totalCredits":150,
                  "source":{"sourceId":"manual-csv", "sourceUrl":"https://example.org/curriculum",
                    "fetchedAt":"2026-12-02T14:22:00+08:00", "contentHash":"%s", "parserVersion":"t09-2",
                    "rawFileId":"dhu/manual-csv/sample.csv"},
                  "courses":[{"courseCode":"%s", "courseName":"演示课程", "credits":3, "category":"专业课",
                    "courseNature":"必修", "suggestedTerm":"1a", "hours":{"total":48,"inClass":32,"outClass":16},
                    "sourceLocation":{"row":2}}]
                }
                """.formatted(major, version, "a".repeat(64), courseCode));
    }

    private ObjectNode course(ObjectNode request) {
        return (ObjectNode) request.at("/courses/0");
    }

    private long created(ObjectNode request) throws Exception {
        var result = call("", request).andExpect(status().isCreated()).andReturn().getResponse();
        return json.readTree(result.getContentAsByteArray()).at("/data/draft/id").asLong();
    }

    private ResultActions call(String path, ObjectNode request) throws Exception {
        return mvc.perform(body(path, request).with(jwt().authorities(WRITE)));
    }

    private MockHttpServletRequestBuilder body(String path, ObjectNode request) throws Exception {
        return post(API + path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(request));
    }
}
