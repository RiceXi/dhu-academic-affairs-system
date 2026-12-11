package com.dhu.courseselection.campus.academic;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:first_round_service_access;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
@AutoConfigureMockMvc
class FirstRoundServiceAccessTest {
    private static final String TOKEN = UUID.randomUUID().toString();
    private static final String API = "/api/v1/internal/academic/enrollment";
    @Autowired MockMvc mvc;

    @DynamicPropertySource
    static void serviceCredential(DynamicPropertyRegistry props) {
        props.add("enrollment.first-round.academic-token", () -> TOKEN);
    }

    @Test
    void onlyReadOperationsAcceptTheDedicatedServiceCredential() throws Exception {
        String bearer = "Bearer " + TOKEN;
        mvc.perform(get(API + "/student-binding").param("username", "unbound").header("Authorization", bearer))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("COMMON_404"));
        mvc.perform(get(API + "/terms/1/teaching-classes/1").header("Authorization", bearer))
                .andExpect(status().isNotFound());
        mvc.perform(post(API + "/student-binding").header("Authorization", bearer)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/admin/academic/enrollment/student-binding").param("username","unbound")
                .header("Authorization", bearer)).andExpect(status().isUnauthorized());
        mvc.perform(get(API + "/student-binding").param("username","unbound")
                .header("Authorization", "Bearer unrelated")).andExpect(status().isUnauthorized());
        mvc.perform(get(API + "/student-binding")).andExpect(status().isUnauthorized());
    }
}
