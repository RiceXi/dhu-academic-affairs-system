package com.dhu.courseselection.campus.academic;

import com.fasterxml.jackson.databind.JsonNode;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItems;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SchedulingIntegrationTest {
    private static final String ADMIN = "/api/v1/admin/schedule";
    private static final String ME = "/api/v1/timetables/me";
    private static final SimpleGrantedAuthority WRITE = new SimpleGrantedAuthority("academic:write");

    @Autowired private MockMvc mvc;
    @Autowired private JdbcClient jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private TeachingTaskService teaching;
    @MockitoBean private TimetableEnrollmentClient enrollments;

    @Test
    void blocksConflictingPublicationAndCreatesNoPartialReadModel() throws Exception {
        var sample = seed("SC-CONFLICT");
        var batch = plan(sample);
        var plan = batch.withObject("/plan");
        var first = (ObjectNode) plan.at("/classes/0");
        var second = (ObjectNode) plan.at("/classes/1");
        first.put("requiredRoomType", "LAB");
        ((ObjectNode) plan.at("/rooms/0")).put("capacity", 12);
        ((ObjectNode) second.at("/meetings/0")).put("weekPattern", "ALL");
        plan.putArray("unavailable")
                .add(json.readTree("""
                        {"kind":"TEACHER","resourceCode":"SC-CONFLICT-T","date":"2026-09-07","periods":[1]}
                        """))
                .add(json.readTree("""
                        {"kind":"ROOM","resourceCode":"ROOM-A","date":"2026-09-07","periods":[1]}
                        """));
        save(sample.term(), batch).andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1));
        admin(post(ADMIN + "/check"), revision(sample, 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.conflicts[*].code", hasItems("ROOM_OVERLAP", "TEACHER_OVERLAP",
                        "GROUP_OVERLAP", "ROOM_CAPACITY", "ROOM_TYPE", "TEACHER_UNAVAILABLE", "ROOM_UNAVAILABLE")));
        admin(post(ADMIN + "/publish"), revision(sample, 1)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SCHEDULE_409_CONFLICTS"))
                .andExpect(jsonPath("$.data.check.conflicts[*].code", hasItems("ROOM_OVERLAP")));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM schedule_publish_log WHERE term_id = :term")
                .param("term", sample.termId()).query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM schedule_entry WHERE teaching_class_id IN (:one,:two)")
                .param("one", sample.first()).param("two", sample.second()).query(Integer.class).single()).isZero();
    }

    @Test
    void publishesConsistentPersonalViewsAndProtectsThemFromDraftEdits() throws Exception {
        var sample = seed("SC-FLOW");
        bind(sample, "TEACHER", "-teacher", "-T").andExpect(status().isOk());
        bind(sample, "STUDENT", "-student", "-S").andExpect(status().isOk());
        bind(sample, "STUDENT", "-other", "-O").andExpect(status().isOk());
        bind(sample, "TEACHER", "-student", "-T").andExpect(status().isBadRequest());

        var request = plan(sample);
        save(sample.term(), request).andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1));
        save(sample.term(), request).andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1));
        me(sample, "-teacher", 1).andExpect(status().isNotFound());
        admin(post(ADMIN + "/check"), revision(sample, 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.conflicts").isEmpty()).andExpect(jsonPath("$.data.entryCount").value(4));
        admin(post(ADMIN + "/publish"), revision(sample, 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.publication.revision").value(1))
                .andExpect(jsonPath("$.data.reused").value(false));
        admin(post(ADMIN + "/publish"), revision(sample, 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reused").value(true));
        admin(post(ADMIN + "/publish"), revision(sample, 1).put("revision", 1.5)).andExpect(status().isBadRequest());
        String publishedWeek = ADMIN + "/" + sample.term() + "/published-week";
        mvc.perform(get(publishedWeek).param("week", "1")
                        .with(jwt().authorities(new SimpleGrantedAuthority("enrollment:read"))))
                .andExpect(status().isForbidden());
        mvc.perform(get(publishedWeek).param("week", "1").param("size", "1")
                        .with(jwt().authorities(new SimpleGrantedAuthority("academic:write"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1))
                .andExpect(jsonPath("$.data.lessons.total").value(2))
                .andExpect(jsonPath("$.data.lessons.items.length()").value(1))
                .andExpect(jsonPath("$.data.lessons.items[0].roomCode").value("ROOM-A"));
        JsonNode teacher = data(me(sample, "-teacher", 1).andExpect(status().isOk()));
        JsonNode student = data(me(sample, "-student", 1).andExpect(status().isOk()));
        assertThat(teacher).isEqualTo(student);
        assertThat(teacher.path("lessons").size()).isEqualTo(2);
        assertThat(teacher.at("/changes/added").size()).isZero();
        assertThat(teacher.at("/changes/removed").size()).isZero();
        assertThat(teacher.at("/lessons/0").path("roomCode").asText()).isEqualTo("ROOM-A");
        assertThat(teacher.at("/lessons/1").path("firstPeriod").asInt()).isEqualTo(3);
        me(sample, "-student", 3).andExpect(status().isOk()).andExpect(jsonPath("$.data.lessons").isEmpty());
        me(sample, "-other", 1).andExpect(status().isOk()).andExpect(jsonPath("$.data.lessons").isEmpty());
        me(sample, "-unbound", 1).andExpect(status().isForbidden());

        var edited = request.deepCopy();
        ((ObjectNode) edited.at("/plan/classes/0/meetings/0")).put("roomCode", "ROOM-B");
        save(sample.term(), edited).andExpect(status().isConflict());
        edited.put("baseRevision", 1);
        save(sample.term(), edited).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.revision").value(2)).andExpect(jsonPath("$.data.publishedRevision").value(1));
        assertThat(data(me(sample, "-student", 1).andExpect(status().isOk()))).isEqualTo(student);
        admin(post(ADMIN + "/check"), revision(sample, 1)).andExpect(status().isConflict());
        admin(post(ADMIN + "/publish"), revision(sample, 2)).andExpect(status().isOk());
        var adjusted = data(me(sample, "-teacher", 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.revision").value(2))
                .andExpect(jsonPath("$.data.lessons[0].roomCode").value("ROOM-B"))
                .andExpect(jsonPath("$.data.changes.added.length()").value(2))
                .andExpect(jsonPath("$.data.changes.added[0].roomCode").value("ROOM-B"))
                .andExpect(jsonPath("$.data.changes.added[*].firstPeriod", hasItems(1, 3)))
                .andExpect(jsonPath("$.data.changes.removed.length()").value(2))
                .andExpect(jsonPath("$.data.changes.removed[0].roomCode").value("ROOM-A")));
        assertThat(data(me(sample, "-student", 1).andExpect(status().isOk()))).isEqualTo(adjusted);
        me(sample, "-other", 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.changes.added").isEmpty())
                .andExpect(jsonPath("$.data.changes.removed").isEmpty());
        me(sample, "-teacher", 2).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.changes.added").isEmpty())
                .andExpect(jsonPath("$.data.changes.removed").isEmpty());
        assertThat(jdbc.sql("SELECT COUNT(*) FROM schedule_publish_log WHERE term_id = :term")
                .param("term", sample.termId()).query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    void detectsImpossibleTravelCalendarAndUnscheduledClasses() throws Exception {
        var sample = seed("SC-TRAVEL");
        var request = plan(sample);
        var plan = request.withObject("/plan");
        plan.put("campusTransferMinutes", 25);
        var first = (ObjectNode) plan.at("/classes/0/meetings/0");
        first.put("weekPattern", "ALL").putArray("periods").add(1);
        var second = (ObjectNode) plan.at("/classes/1/meetings/0");
        second.put("weekPattern", "ALL").put("roomCode", "ROOM-B").putArray("periods").add(2);
        save(sample.term(), request).andExpect(status().isOk());
        admin(post(ADMIN + "/check"), revision(sample, 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.conflicts[*].code", hasItems("CAMPUS_TRANSFER")));
        request.put("baseRevision", 1);
        plan.withArray("classes").remove(1);
        plan.withObject("/calendar").put("weeks", 3);
        save(sample.term(), request).andExpect(status().isOk());
        admin(post(ADMIN + "/check"), revision(sample, 2)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.conflicts[*].code", hasItems("INVALID_CALENDAR", "UNSCHEDULED_CLASS")));
        mvc.perform(post(ADMIN + "/publish").with(jwt().authorities(new SimpleGrantedAuthority("academic:read")))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(revision(sample, 2))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['" + ADMIN + "/publish'].post.responses['409']").exists());
    }

    @Test
    void selectsOnlyConfirmedClassesInThePublishedWeekAndKeepsTeachingAssignments() throws Exception {
        var sample = seed("SC-PERSONAL");
        var otherTerm = seed("SC-PERSONAL-OTHER");
        bind(sample, "TEACHER", "-teacher", "-T").andExpect(status().isOk());
        bind(sample, "STUDENT", "-student", "-S").andExpect(status().isOk());
        bind(sample, "STUDENT", "-other", "-O").andExpect(status().isOk());
        save(sample.term(), plan(sample)).andExpect(status().isOk());
        admin(post(ADMIN + "/publish"), revision(sample, 1)).andExpect(status().isOk());
        save(otherTerm.term(), plan(otherTerm)).andExpect(status().isOk());
        admin(post(ADMIN + "/publish"), revision(otherTerm, 1)).andExpect(status().isOk());

        when(enrollments.configured()).thenReturn(true);
        when(enrollments.confirmedClasses("token")).thenReturn(List.of(sample.first(), otherTerm.first()));
        me(sample, "-other", 1).andExpect(status().isOk()).andExpect(jsonPath("$.data.lessons.length()").value(2))
                .andExpect(jsonPath("$.data.lessons[0].teachingClassId").value(sample.first()));
        me(sample, "-student", 2).andExpect(status().isOk()).andExpect(jsonPath("$.data.lessons").isEmpty());

        when(enrollments.confirmedClasses("token")).thenReturn(List.of());
        me(sample, "-student", 1).andExpect(status().isOk()).andExpect(jsonPath("$.data.lessons").isEmpty());
        me(sample, "-teacher", 1).andExpect(status().isOk()).andExpect(jsonPath("$.data.lessons.length()").value(2));
        verify(enrollments, times(3)).confirmedClasses("token");
    }

    private Sample seed(String term) {
        jdbc.sql("""
                INSERT INTO academic_term (code, name, starts_on, ends_on)
                VALUES (:code, 'Schedule term', '2026-09-07', '2026-10-04')
                """).param("code", term).update();
        long termId = jdbc.sql("SELECT id FROM academic_term WHERE code = :code").param("code", term)
                .query(Long.class).single();
        jdbc.sql("INSERT INTO department (code, name) VALUES (:code, 'Demo department')")
                .param("code", term + "-DEP").update();
        long dept = jdbc.sql("SELECT id FROM department WHERE code = :code").param("code", term + "-DEP")
                .query(Long.class).single();
        jdbc.sql("INSERT INTO major (code, name, department_id) VALUES (:code, 'Demo major', :dep)")
                .param("code", term + "-M").param("dep", dept).update();
        long major = jdbc.sql("SELECT id FROM major WHERE code = :code").param("code", term + "-M")
                .query(Long.class).single();
        jdbc.sql("INSERT INTO teacher (code, name, department_id) VALUES (:code, 'Demo teacher', :dep)")
                .param("code", term + "-T").param("dep", dept).update();
        student(term + "-S", term + "-G", major);
        student(term + "-O", term + "-X", major);
        account(term + "-teacher", "TEACHER");
        account(term + "-student", "STUDENT");
        account(term + "-other", "STUDENT");
        var classes = teaching.save(new TeachingTask.Request(term, term + "-COURSE", "测试课程", term + "-DEP",
                null, java.util.List.of(
                new TeachingTask.Section("000031", "1", 35, null, null, null,
                        java.util.List.of(term + "-T"), null, null, null),
                new TeachingTask.Section("000032", "2", 35, null, null, null,
                        java.util.List.of(term + "-T"), null, null, null))), "test-admin").draft().classes();
        return new Sample(term, termId, classes.get(0).id(), classes.get(1).id());
    }

    private void student(String code, String groupCode, long major) {
        jdbc.sql("""
                INSERT INTO class_group (code, name, major_id, grade_year)
                VALUES (:code, 'Demo group', :major, 2026)
                """).param("code", groupCode).param("major", major).update();
        jdbc.sql("""
                INSERT INTO student (code, name, class_group_id)
                SELECT :code, 'Demo student', id FROM class_group WHERE code = :group
                """).param("code", code).param("group", groupCode).update();
    }

    private void account(String username, String role) {
        jdbc.sql("INSERT INTO app_user (username, password_hash, display_name) VALUES (:user, 'fixture', 'Demo user')")
                .param("user", username).update();
        jdbc.sql("""
                INSERT INTO app_user_role (user_id, role_id)
                SELECT u.id, r.id FROM app_user u CROSS JOIN app_role r WHERE u.username = :user AND r.code = :role
                """).param("user", username).param("role", role).update();
    }

    private ObjectNode plan(Sample sample) throws Exception {
        return (ObjectNode) json.readTree("""
                {"baseRevision":0,"plan":{
                  "calendar":{"firstMonday":"2026-09-07","weeks":4,"closedDates":["2026-09-21"]},
                  "periods":[{"number":1,"startsAt":"08:00:00","endsAt":"08:45:00"},
                    {"number":2,"startsAt":"08:55:00","endsAt":"09:40:00"},
                    {"number":3,"startsAt":"10:00:00","endsAt":"10:45:00"}],
                  "rooms":[{"code":"ROOM-A","campusCode":"SONG","type":"NORMAL","capacity":60},
                    {"code":"ROOM-B","campusCode":"YAN","type":"NORMAL","capacity":60}],
                  "classes":[{"teachingClassId":%d,"classGroupCodes":["%s-G"],"meetings":[
                    {"roomCode":"ROOM-A","firstWeek":1,"lastWeek":4,"weekPattern":"ODD","dayOfWeek":1,"periods":[1,3]}]},
                    {"teachingClassId":%d,"classGroupCodes":["%s-G"],"meetings":[
                    {"roomCode":"ROOM-A","firstWeek":1,"lastWeek":4,"weekPattern":"EVEN","dayOfWeek":1,"periods":[1]}]}]
                }}
                """.formatted(sample.first(), sample.term(), sample.second(), sample.term()));
    }

    private ObjectNode revision(Sample sample, int revision) {
        return json.createObjectNode().put("termCode", sample.term()).put("revision", revision);
    }

    private ResultActions bind(Sample sample, String role, String userSuffix, String codeSuffix) throws Exception {
        return admin(put(ADMIN + "/accounts/" + sample.term() + userSuffix),
                json.createObjectNode().put("kind", role).put("code", sample.term() + codeSuffix));
    }

    private ResultActions save(String term, ObjectNode request) throws Exception {
        return admin(put(ADMIN + "/" + term + "/draft"), request);
    }

    private ResultActions admin(MockHttpServletRequestBuilder builder, JsonNode body) throws Exception {
        return mvc.perform(builder.with(jwt().authorities(WRITE)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(body)));
    }

    private ResultActions me(Sample sample, String userSuffix, int week) throws Exception {
        return mvc.perform(get(ME).param("termCode", sample.term()).param("week", Integer.toString(week))
                .with(jwt().jwt(token -> token.subject(sample.term() + userSuffix))));
    }

    private JsonNode data(ResultActions response) throws Exception {
        return json.readTree(response.andReturn().getResponse().getContentAsByteArray()).path("data");
    }

    private record Sample(String term, long termId, long first, long second) {}
}
