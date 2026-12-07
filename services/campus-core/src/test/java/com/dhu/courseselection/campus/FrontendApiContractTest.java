package com.dhu.courseselection.campus;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FrontendApiContractTest {
    private static final String CURRICULUM = "/api/v1/admin/academic/curriculum/plans";
    private static final String TEACHING = "/api/v1/admin/academic/teaching/tasks";
    private static final String SCHEDULE = "/api/v1/admin/schedule";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Test
    void documentsDistinctImportAndSchedulingPayloadsAndSuccessfulResponses() throws Exception {
        byte[] response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        JsonNode spec = json.readTree(response);
        JsonNode paths = spec.path("paths");
        JsonNode schemas = spec.at("/components/schemas");
        assertThat(requestSchema(paths, CURRICULUM + "/preview", "post")).endsWith("/CurriculumDraftRequest");
        assertThat(requestSchema(paths, CURRICULUM, "post")).endsWith("/CurriculumDraftRequest");
        assertThat(requestSchema(paths, SCHEDULE + "/{termCode}/draft", "put")).endsWith("/ScheduleDraftRequest");
        assertThat(schemas.at("/CurriculumDraftRequest/properties/courses").isObject()).isTrue();
        assertThat(schemas.at("/ScheduleDraftRequest/properties/plan").isObject()).isTrue();
        assertThat(schemas.at("/Section/properties/meetings/items/$ref").asText()).endsWith("/TeachingClassMeeting");
        assertThat(schemas.at("/ClassPlan/properties/meetings/items/$ref").asText()).endsWith("/ScheduleMeeting");
        assertThat(schemas.at("/Course/properties/sourceLocation/$ref").asText()).endsWith("/CurriculumSourceLocation");
        assertThat(schemas.at("/Section/properties/sourceLocation/$ref").asText()).endsWith("/TeachingSourceLocation");

        for (String endpoint : new String[]{CURRICULUM, TEACHING}) {
            assertThat(responseSchema(paths, endpoint, "200")).isNotBlank();
            assertThat(responseSchema(paths, endpoint, "201")).isEqualTo(responseSchema(paths, endpoint, "200"));
        }
        assertThat(responseSchema(paths, SCHEDULE + "/publish", "200")).endsWith("/ApiResponsePublishResult");
        assertThat(responseSchema(paths, SCHEDULE + "/publish", "409")).endsWith("/ApiResponsePublishResult");
        assertThat(paths.path("/api/v1/auth/me").at("/get/security/0/bearerAuth").isArray()).isTrue();
        assertThat(paths.path("/api/v1/admin/audit-logs").at("/get/security/0/bearerAuth").isArray()).isTrue();
        for (String endpoint : new String[]{"login", "refresh", "logout"}) {
            assertThat(paths.path("/api/v1/auth/" + endpoint).at("/post/security").isMissingNode()).isTrue();
        }
        assertThat(responseSchema(paths, "/api/v1/auth/refresh", "200"))
                .isEqualTo(responseSchema(paths, "/api/v1/auth/login", "200"))
                .isNotBlank();
        assertThat(schemas.at("/LoginResponse/properties/refreshToken").isObject()).isTrue();
    }

    private String requestSchema(JsonNode paths, String endpoint, String method) {
        return paths.path(endpoint).path(method).at("/requestBody/content/application~1json/schema/$ref").asText();
    }

    private String responseSchema(JsonNode paths, String endpoint, String status) {
        return paths.path(endpoint).path("post").path("responses").path(status)
                .at("/content/application~1json/schema/$ref").asText();
    }
}
