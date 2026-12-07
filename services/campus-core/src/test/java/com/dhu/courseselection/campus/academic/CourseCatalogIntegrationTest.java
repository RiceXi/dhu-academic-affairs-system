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
}
