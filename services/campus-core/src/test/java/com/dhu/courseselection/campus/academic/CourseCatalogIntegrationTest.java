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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CourseCatalogIntegrationTest {
    private static final String API = "/api/v1/admin/academic/catalog/batches";
    private static final SimpleGrantedAuthority WRITE = new SimpleGrantedAuthority("academic:write");
    private static final String REQUEST = """
            {
              "termCode":"CATALOG-TEST",
              "source":{
                "sourceId":"dhu-public-query-export", "sourceUrl":"https://example.org/catalog",
                "fetchedAt":"2026-12-02T06:22:00Z", "contentHash":"%s",
                "parserVersion":"t08-3", "rawFileId":"dhu/example.html"
              },
              "courses":[
                {"courseCode":"001001","courseName":"目录名称","credits":3,"department":"演示学院",
                 "sourceLocation":{"table":1,"row":2}},
                {"courseCode":"001002","courseName":"目录第二门","credits":2,"department":"演示学院"}
              ]
            }
            """.formatted("b".repeat(64));

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;

    @Test
    void importsAndReplaysTheBatchWithoutChangingExistingCourseNames() throws Exception {
        jdbc.sql("""
                INSERT INTO academic_term (code, name, starts_on, ends_on)
                VALUES ('CATALOG-TEST', '演示学期', '2026-09-01', '2027-01-01')
                """).update();
        jdbc.sql("INSERT INTO course (code, name) VALUES ('001001', '既有名称')").update();
        byte[] created = mvc.perform(post(API).contentType(MediaType.APPLICATION_JSON).content(REQUEST)
                        .with(jwt().authorities(WRITE))).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.courseCount").value(2)).andReturn().getResponse().getContentAsByteArray();
        long batchId = json.readTree(created).at("/data/batchId").asLong();
        mvc.perform(post(API).contentType(MediaType.APPLICATION_JSON)
                        .content(REQUEST.replace("06:22:00Z", "07:00:00Z")).with(jwt().authorities(WRITE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.batchId").value(batchId))
                .andExpect(jsonPath("$.data.reused").value(true));
        mvc.perform(get(API + "/" + batchId).param("size", "1").with(jwt().authorities(WRITE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.courses.total").value(2))
                .andExpect(jsonPath("$.data.courses.items[0].courseCode").value("001001"))
                .andExpect(jsonPath("$.data.courses.items[0].department").value("演示学院"))
                .andExpect(jsonPath("$.data.courses.items[0].sourceLocation.row").value(2))
                .andExpect(jsonPath("$.data.source.fetchedAt").value("2026-12-02T06:22:00Z"));
        assertThat(jdbc.sql("SELECT name FROM course WHERE code = '001001'").query(String.class).single())
                .isEqualTo("既有名称");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM audit_log WHERE action = 'COURSE_CATALOG_IMPORT' AND resource = :path")
                .param("path", "course-catalog/batches/" + batchId).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void rejectsUnknownTermsAndUnusableRowsBeforeImport() throws Exception {
        for (String invalid : new String[]{
                REQUEST.replace("CATALOG-TEST", "UNKNOWN-TERM"),
                REQUEST.replace("001002", "001001"),
                REQUEST.replace("演示学院", "")
        }) {
            mvc.perform(post(API).contentType(MediaType.APPLICATION_JSON).content(invalid).with(jwt().authorities(WRITE)))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post(API).contentType(MediaType.APPLICATION_JSON).content(REQUEST)
                        .with(jwt().authorities(new SimpleGrantedAuthority("academic:read"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void listsSavedBatchesAndPreviewsDiffsWithoutSavingOrRemovingRecords() throws Exception {
        jdbc.sql("""
                INSERT INTO academic_term (code, name, starts_on, ends_on)
                VALUES ('CATALOG-CONSOLE', '演示学期', '2026-09-01', '2027-01-01')
                """).update();
        String request = REQUEST.replace("CATALOG-TEST", "CATALOG-CONSOLE");
        byte[] created = mvc.perform(post(API).contentType(MediaType.APPLICATION_JSON).content(request)
                        .with(jwt().authorities(WRITE))).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsByteArray();
        long batch = json.readTree(created).at("/data/batchId").asLong();

        String changes = request.replace("目录名称", "更新名称").replace("001002", "001003");
        mvc.perform(post(API + "/preview").param("baseBatchId", Long.toString(batch))
                        .contentType(MediaType.APPLICATION_JSON).content(changes).with(jwt().authorities(WRITE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.added[0].courseCode").value("001003"))
                .andExpect(jsonPath("$.data.modified[0].before.courseName").value("目录名称"))
                .andExpect(jsonPath("$.data.modified[0].after.courseName").value("更新名称"))
                .andExpect(jsonPath("$.data.missing[0].courseCode").value("001002"))
                .andExpect(jsonPath("$.data.reviewItems").isEmpty());
        mvc.perform(post(API + "/preview").param("baseBatchId", Long.toString(batch))
                        .contentType(MediaType.APPLICATION_JSON).content(request.replace("\"row\":2", "\"row\":9"))
                        .with(jwt().authorities(WRITE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.unchanged").value(2));

        mvc.perform(get(API).param("termCode", "catalog-console").param("size", "1").with(jwt().authorities(WRITE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].batchId").value(batch))
                .andExpect(jsonPath("$.data.items[0].rollbackSupported").value(true))
                .andExpect(jsonPath("$.data.items[0].current").value(true));
        mvc.perform(get(API + "/" + batch).with(jwt().authorities(WRITE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.courses.total").value(2));
    }

    @Test
    void rollsBackToThePreviousBatchAndRetainsSnapshotAndAuditHistory() throws Exception {
        jdbc.sql("""
                INSERT INTO academic_term (code, name, starts_on, ends_on)
                VALUES ('CATALOG-ROLLBACK', '演示学期', '2026-09-01', '2027-01-01')
                """).update();
        String original = REQUEST.replace("CATALOG-TEST", "CATALOG-ROLLBACK")
                .replace("001001", "RBACK001").replace("001002", "RBACK002");
        String revised = original.replace("目录名称", "更新名称").replace("RBACK002", "RBACK003");
        long first = createBatch(original);
        long latest = createBatch(revised);
        String rollback = API + "/" + latest + "/rollback";

        mvc.perform(post(rollback)).andExpect(status().isUnauthorized());
        mvc.perform(post(rollback).with(jwt().authorities(new SimpleGrantedAuthority("academic:read"))))
                .andExpect(status().isForbidden());
        mvc.perform(post(API + "/9223372036854775807/rollback").with(jwt().authorities(WRITE)))
                .andExpect(status().isNotFound());
        mvc.perform(get(API + "/" + latest).with(jwt().authorities(WRITE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.current").value(true));

        byte[] response = mvc.perform(post(rollback).with(jwt().authorities(WRITE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.batchId").value(latest))
                .andExpect(jsonPath("$.data.currentBatchId").value(first))
                .andExpect(jsonPath("$.data.alreadyRolledBack").value(false))
                .andExpect(jsonPath("$.data.rolledBackAt").isString())
                .andReturn().getResponse().getContentAsByteArray();
        String rolledBackAt = json.readTree(response).at("/data/rolledBackAt").asText();
        mvc.perform(post(rollback).with(jwt().authorities(WRITE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.alreadyRolledBack").value(true))
                .andExpect(jsonPath("$.data.rolledBackAt").value(rolledBackAt))
                .andExpect(jsonPath("$.data.currentBatchId").value(first));
        mvc.perform(post(API).contentType(MediaType.APPLICATION_JSON).content(revised).with(jwt().authorities(WRITE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.batchId").value(latest))
                .andExpect(jsonPath("$.data.reused").value(true))
                .andExpect(jsonPath("$.data.rolledBackAt").value(rolledBackAt));

        mvc.perform(get(API).param("termCode", "CATALOG-ROLLBACK").with(jwt().authorities(WRITE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items[0].rollbackSupported").value(false))
                .andExpect(jsonPath("$.data.items[0].current").value(false))
                .andExpect(jsonPath("$.data.items[1].current").value(true));
        mvc.perform(get(API + "/" + latest).with(jwt().authorities(WRITE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.rolledBackAt").value(rolledBackAt))
                .andExpect(jsonPath("$.data.courses.items[0].courseName").value("更新名称"))
                .andExpect(jsonPath("$.data.source.sourceId").value("dhu-public-query-export"));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM audit_log WHERE action = 'COURSE_CATALOG_ROLLBACK' AND resource = :path")
                .param("path", "course-catalog/batches/" + latest).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT name FROM course WHERE code = 'RBACK003'").query(String.class).single())
                .isEqualTo("目录第二门");

        mvc.perform(post(API + "/" + first + "/rollback").with(jwt().authorities(WRITE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.currentBatchId").doesNotExist());
        long corrected = createBatch(revised.replace("更新名称", "更正名称"));
        mvc.perform(get(API + "/" + corrected).with(jwt().authorities(WRITE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.current").value(true));
    }

    private long createBatch(String request) throws Exception {
        byte[] created = mvc.perform(post(API).contentType(MediaType.APPLICATION_JSON).content(request)
                        .with(jwt().authorities(WRITE))).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsByteArray();
        return json.readTree(created).at("/data/batchId").asLong();
    }

    @Test
    void returnsStructuredPreviewErrorsAndRejectsUnsupportedRequests() throws Exception {
        jdbc.sql("""
                INSERT INTO academic_term (code, name, starts_on, ends_on)
                VALUES ('CATALOG-PREVIEW', '演示学期', '2026-09-01', '2027-01-01')
                """).update();
        String request = REQUEST.replace("CATALOG-TEST", "CATALOG-PREVIEW");
        mvc.perform(post(API + "/preview").contentType(MediaType.APPLICATION_JSON)
                        .content(request.replace("001001", "001002")).with(jwt().authorities(WRITE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.reviewItems[0].field").value("courses[1].courseCode"))
                .andExpect(jsonPath("$.data.reviewItems[0].reason").value("DUPLICATE_COURSE_CODE"))
                .andExpect(jsonPath("$.data.added").isEmpty());
        mvc.perform(post(API + "/preview").contentType(MediaType.APPLICATION_JSON)
                        .content(request.replace("目录名称", "")).with(jwt().authorities(WRITE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewItems[0].field").value("courses[0].courseName"))
                .andExpect(jsonPath("$.data.reviewItems[0].reason").value("INVALID_FIELD"));
        mvc.perform(post(API + "/preview").contentType(MediaType.TEXT_PLAIN).content("example")
                        .with(jwt().authorities(WRITE)))
                .andExpect(status().isUnsupportedMediaType()).andExpect(jsonPath("$.code").value("COMMON_415"));
        mvc.perform(get(API).param("termCode", "CATALOG-PREVIEW").param("size", "101").with(jwt().authorities(WRITE)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COMMON_400"));
        mvc.perform(get(API).param("termCode", "CATALOG-PREVIEW")
                        .with(jwt().authorities(new SimpleGrantedAuthority("academic:read"))))
                .andExpect(status().isForbidden());
    }
}
