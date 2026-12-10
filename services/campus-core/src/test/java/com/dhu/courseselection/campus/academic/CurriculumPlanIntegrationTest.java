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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CurriculumPlanIntegrationTest {
    private static final String API = "/api/v1/admin/academic/curriculum/plans";
    private static final String STUDENT_API = "/api/v1/curriculum/me";
    private static final SimpleGrantedAuthority WRITE = new SimpleGrantedAuthority("academic:write");
    private static final SimpleGrantedAuthority STUDENT = new SimpleGrantedAuthority("ROLE_STUDENT");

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
    void publishesAndReplacesTheVersionVisibleToStudentsInTheSameCohort() throws Exception {
        createMajor("PLAN-PUBLISH");
        createMajor("PLAN-OTHER");
        bindStudent("plan-reader", "PLAN-PUBLISH", 2026);
        bindStudent("plan-other-year", "PLAN-PUBLISH", 2025);
        bindStudent("plan-other-major", "PLAN-OTHER", 2026);
        var original = draft("PLAN-PUBLISH", "v1", "PUB-C1");
        long first = created(original);
        long next = created(draft("PLAN-PUBLISH", "v2", "PUB-C2"));
        created(draft("PLAN-PUBLISH", "v1", "PUB-OTHER").put("gradeYear", 2025));

        mvc.perform(versions("plan-publish", "2026").with(jwt().authorities(WRITE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].status").value("DRAFT"))
                .andExpect(jsonPath("$.data[1].id").value(first));
        mvc.perform(versions("plan-publish", "1899").with(jwt().authorities(WRITE)))
                .andExpect(status().isBadRequest());
        mvc.perform(versions("plan-publish", "2026").with(jwt().authorities(STUDENT)))
                .andExpect(status().isForbidden());
        readPublished("plan-reader").andExpect(status().isNotFound());
        mvc.perform(publishRequest(first, 0).with(jwt().authorities(STUDENT)))
                .andExpect(status().isForbidden());

        publish(first, 0).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("PUBLISHED"));
        publish(first, 0).andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT COUNT(*) FROM audit_log WHERE action = 'CURRICULUM_PLAN_PUBLISH' AND resource = :r")
                .param("r", "curriculum/plans/" + first).query(Integer.class).single()).isEqualTo(1);
        readPublished("plan-reader").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version.id").value(first))
                .andExpect(jsonPath("$.data.courses[0].courseCode").value("PUB-C1"))
                .andExpect(jsonPath("$.data.courses[0].hours.total").value(48))
                .andExpect(jsonPath("$.data.courses[0].sourceLocation").doesNotExist())
                .andExpect(jsonPath("$.data.source").doesNotExist());
        readPublished("plan-other-year").andExpect(status().isNotFound());
        readPublished("plan-other-major").andExpect(status().isNotFound());
        readPublished("student").andExpect(status().isNotFound());
        mvc.perform(get(STUDENT_API).with(jwt().authorities(WRITE))).andExpect(status().isForbidden());
        mvc.perform(get(STUDENT_API)).andExpect(status().isUnauthorized());

        publish(next, 0).andExpect(status().isConflict());
        publish(next, first).andExpect(status().isOk());
        publish(first, next).andExpect(status().isConflict());
        mvc.perform(get(API + "/" + first).with(jwt().authorities(WRITE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ARCHIVED"));
        call("", original).andExpect(status().isOk()).andExpect(jsonPath("$.data.draft.id").value(first));
        readPublished("plan-reader").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version.id").value(next))
                .andExpect(jsonPath("$.data.courses[0].courseCode").value("PUB-C2"));

        jdbc.sql("UPDATE student SET active = FALSE WHERE code = 'plan-reader'").update();
        readPublished("plan-reader").andExpect(status().isNotFound());
    }

    @Test
    void competingPublicationsWithTheSameBaseCanPublishOnlyOneVersion() throws Exception {
        createMajor("PLAN-PUBLISH-RACE");
        long first = created(draft("PLAN-PUBLISH-RACE", "v1", "PUB-RACE-1"));
        long second = created(draft("PLAN-PUBLISH-RACE", "v2", "PUB-RACE-2"));
        try (var threads = Executors.newFixedThreadPool(2)) {
            var left = threads.submit(() -> publish(first, 0).andReturn().getResponse().getStatus());
            var right = threads.submit(() -> publish(second, 0).andReturn().getResponse().getStatus());
            assertThat(List.of(left.get(10, TimeUnit.SECONDS), right.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        }
        assertThat(jdbc.sql("SELECT status FROM curriculum_plan WHERE id IN (:ids)")
                .param("ids", List.of(first, second)).query(String.class).list())
                .containsExactlyInAnyOrder("PUBLISHED", "DRAFT");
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
                .andExpect(jsonPath("$.paths['" + API + "/preview'].post.security[0].bearerAuth").isArray())
                .andExpect(jsonPath("$.paths['" + API + "'].get.responses['200']").exists())
                .andExpect(jsonPath("$.paths['" + API + "/{id}/publish'].post.responses['409']").exists())
                .andExpect(jsonPath("$.paths['" + STUDENT_API + "'].get.security[0].bearerAuth").isArray());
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

    @Test
    void looksUpApprovedAlternativesOnlyForTheSpecifiedCurriculumAndDirection() throws Exception {
        createMajor("RETAKE");
        var request = draft("RETAKE", "v1", "000101");
        long planId = created(request);
        created(request.deepCopy().put("planVersion", "v2"));
        created(request.deepCopy().put("gradeYear", 2025));
        request.withArray("courses").add(course(request).deepCopy().put("courseCode", "000201"));
        created(request.deepCopy().put("planVersion", "with-both"));
        jdbc.sql("INSERT INTO course (code, name) VALUES ('000202', '演示替代课程一'), ('000203', '演示替代课程二')")
                .update();

        String path = API + "/" + planId + "/substitutions/000101";
        String body = """
                {"baseVersion":0,"approvalReference":"DEMO-2026-01",
                 "alternatives":[["000203","000202"],["000201"]]}
                """;
        changeSubstitutions(path, body).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(1))
                .andExpect(jsonPath("$.data.curriculumCredits").value(3.0))
                .andExpect(jsonPath("$.data.alternatives[0][0]").value("000201"))
                .andExpect(jsonPath("$.data.alternatives[1][0]").value("000202"))
                .andExpect(jsonPath("$.data.alternatives[1][1]").value("000203"));
        changeSubstitutions(path, body).andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value(1));
        String lookup = "/api/v1/admin/academic/curriculum/substitutions";
        var exact = get(lookup).param("gradeYear", "2026").param("majorCode", "retake")
                .param("planVersion", "v1").param("courseCode", "000101");
        mvc.perform(exact.with(jwt().authorities(WRITE))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.planId").value(planId))
                .andExpect(jsonPath("$.data.approvalReference").value("DEMO-2026-01"));
        for (String scope : List.of("2026:v2", "2025:v1", "2026:with-both")) {
            String[] parts = scope.split(":");
            mvc.perform(get(lookup).param("gradeYear", parts[0]).param("majorCode", "RETAKE")
                            .param("planVersion", parts[1]).param("courseCode", "000101").with(jwt().authorities(WRITE)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.alternatives").isEmpty());
        }
        mvc.perform(get(lookup).param("gradeYear", "2026").param("majorCode", "RETAKE")
                        .param("planVersion", "with-both").param("courseCode", "000201").with(jwt().authorities(WRITE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.alternatives").isEmpty());
        assertThat(jdbc.sql("SELECT COUNT(*) FROM audit_log WHERE action = 'CURRICULUM_SUBSTITUTION_UPDATE' AND resource = :path")
                .param("path", "curriculum/plans/" + planId + "/substitutions/000101").query(Integer.class).single())
                .isEqualTo(1);
    }

    @Test
    void rejectsStaleAndInvalidAlternativesAndCanClearAnExistingApproval() throws Exception {
        createMajor("RETAKE-CHECKS");
        long planId = created(draft("RETAKE-CHECKS", "v1", "SUB-ORIGINAL"));
        jdbc.sql("INSERT INTO course (code, name) VALUES ('SUB-VALID', '演示替代课程')").update();
        String path = API + "/" + planId + "/substitutions/SUB-ORIGINAL";
        for (String invalid : List.of("[[\"SUB-ORIGINAL\"]]", "[[\"UNKNOWN\"]]",
                "[[\"SUB-VALID\",\"sub-valid\"]]", "[[\"SUB-VALID\"],[\"sub-valid\"]]", "[[]]", "[null]")) {
            changeSubstitutions(path, change(0, invalid)).andExpect(status().isBadRequest());
        }
        mvc.perform(put(path).contentType(MediaType.APPLICATION_JSON).content(change(0, "[[\"SUB-VALID\"]]"))
                        .with(jwt().authorities(new SimpleGrantedAuthority("academic:read"))))
                .andExpect(status().isForbidden());
        changeSubstitutions(path, change(0, "[[\"SUB-VALID\"]]")).andExpect(status().isOk());
        changeSubstitutions(path, change(0, "[]")).andExpect(status().isConflict());
        changeSubstitutions(path, change(1, "[]")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(2))
                .andExpect(jsonPath("$.data.alternatives").isEmpty());
        changeSubstitutions(path, change(1, "[[\"SUB-VALID\"]]")).andExpect(status().isConflict());
        mvc.perform(get("/api/v1/admin/academic/curriculum/substitutions").param("gradeYear", "1899")
                        .param("majorCode", "RETAKE-CHECKS").param("planVersion", "v1")
                        .param("courseCode", "SUB-ORIGINAL").with(jwt().authorities(WRITE)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COMMON_400"));
    }

    @Test
    void competingSubstitutionUpdatesCannotOverwriteEachOther() throws Exception {
        createMajor("RETAKE-RACE");
        long planId = created(draft("RETAKE-RACE", "v1", "SUB-RACE"));
        jdbc.sql("INSERT INTO course (code, name) VALUES ('SUB-RACE-A', '替代一'), ('SUB-RACE-B', '替代二')")
                .update();
        String path = API + "/" + planId + "/substitutions/SUB-RACE";
        try (var threads = Executors.newFixedThreadPool(2)) {
            var first = threads.submit(() -> changeSubstitutions(path, change(0, "[[\"SUB-RACE-A\"]]"))
                    .andReturn().getResponse().getStatus());
            var second = threads.submit(() -> changeSubstitutions(path, change(0, "[[\"SUB-RACE-B\"]]"))
                    .andReturn().getResponse().getStatus());
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        }
        assertThat(jdbc.sql("SELECT COUNT(*) FROM curriculum_substitution_course WHERE plan_id = :plan")
                .param("plan", planId).query(Integer.class).single()).isEqualTo(1);
    }

    private ResultActions changeSubstitutions(String path, String body) throws Exception {
        return mvc.perform(put(path).contentType(MediaType.APPLICATION_JSON).content(body).with(jwt().authorities(WRITE)));
    }

    private String change(long version, String alternatives) {
        return """
                {"baseVersion":%d,"approvalReference":"DEMO-2026-02","alternatives":%s}
                """.formatted(version, alternatives);
    }

    private void createMajor(String code) {
        String department = code + "-DEP";
        jdbc.sql("INSERT INTO department (code, name) VALUES (:code, '演示学院')").param("code", department).update();
        jdbc.sql("""
                INSERT INTO major (code, name, department_id)
                SELECT :major, '演示专业', id FROM department WHERE code = :department
                """).param("major", code).param("department", department).update();
    }

    private void bindStudent(String username, String majorCode, int gradeYear) {
        jdbc.sql("""
                INSERT INTO app_user (username, password_hash, display_name) VALUES (:username, 'unused', '演示账号')
                """).param("username", username).update();
        jdbc.sql("""
                INSERT INTO app_user_role (user_id, role_id)
                SELECT u.id, r.id FROM app_user u CROSS JOIN app_role r WHERE u.username = :name AND r.code = 'STUDENT'
                """).param("name", username).update();
        jdbc.sql("""
                INSERT INTO class_group (code, name, major_id, grade_year)
                SELECT :name, '演示班级', id, :year FROM major WHERE code = :major
                """).param("name", username).param("year", gradeYear).param("major", majorCode).update();
        jdbc.sql("""
                INSERT INTO student (code, name, class_group_id)
                SELECT :name, '演示学生', id FROM class_group WHERE code = :name
                """).param("name", username).update();
        jdbc.sql("""
                INSERT INTO timetable_account (user_id, student_id)
                SELECT u.id, s.id FROM app_user u JOIN student s ON s.code = u.username WHERE u.username = :name
                """).param("name", username).update();
    }

    private MockHttpServletRequestBuilder versions(String major, String year) {
        return get(API).param("majorCode", major).param("gradeYear", year);
    }

    private MockHttpServletRequestBuilder publishRequest(long id, long base) {
        return post(API + "/" + id + "/publish").contentType(MediaType.APPLICATION_JSON)
                .content(json.createObjectNode().put("basePlanId", base).toString());
    }

    private ResultActions publish(long id, long base) throws Exception {
        return mvc.perform(publishRequest(id, base).with(jwt().authorities(WRITE)));
    }

    private ResultActions readPublished(String username) throws Exception {
        return mvc.perform(get(STUDENT_API).with(jwt().jwt(token -> token.subject(username)).authorities(STUDENT)));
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
