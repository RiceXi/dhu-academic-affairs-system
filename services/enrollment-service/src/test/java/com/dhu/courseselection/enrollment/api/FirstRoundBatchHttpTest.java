package com.dhu.courseselection.enrollment.api;

import com.dhu.courseselection.enrollment.selection.AcademicEligibility;
import com.dhu.courseselection.enrollment.selection.StudentIdentityLookup;
import com.dhu.courseselection.enrollment.selection.allocation.FirstRoundAllocation;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"enrollment.first-round.enabled=true",
        "enrollment.first-round.jdbc-url=jdbc:h2:mem:batchhttp;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "enrollment.first-round.username=sa"})
@AutoConfigureMockMvc
class FirstRoundBatchHttpTest {
    private static final String KEY = UUID.randomUUID().toString();
    private static final String ADMIN = "/api/v1/admin/enrollment/first-rounds/7";
    private static final String RESULT = "/api/v1/enrollment/first-rounds/7/results";
    @Autowired MockMvc mvc;
    @MockitoBean StudentIdentityLookup identities;
    @MockitoBean AcademicEligibility eligibility;
    @MockitoBean FirstRoundAllocation allocation;

    @DynamicPropertySource
    static void issuer(DynamicPropertyRegistry registry) {
        registry.add("JWT_SECRET", () -> KEY);
        registry.add("JWT_ISSUER", () -> "demo-campus");
    }

    static String bearer(String... roles) throws Exception {
        return "Bearer " + FirstRoundHttpTest.token(KEY, "demo-campus", List.of(roles), 120);
    }

    @Test
    void onlyAuthorizedAdministratorCanStageOrPublish() throws Exception {
        for (String action : List.of("/draw", "/publish")) {
            mvc.perform(post(ADMIN + action)).andExpect(status().isUnauthorized());
            mvc.perform(post(ADMIN + action).header("Authorization", bearer("ROLE_STUDENT", "enrollment:write")))
                    .andExpect(status().isForbidden());
            mvc.perform(post(ADMIN + action).header("Authorization", bearer("ROLE_ADMIN", "enrollment:read")))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(allocation);
        var admin = bearer("ROLE_ADMIN", "enrollment:write");
        mvc.perform(post(ADMIN + "/draw").header("Authorization", admin)).andExpect(status().isOk());
        mvc.perform(post(ADMIN + "/publish").header("Authorization", admin)).andExpect(status().isOk());
        verify(allocation).draw(7, "demo-user");
        verify(allocation).publish(7, "demo-user");
    }

    @Test
    void drawReturnsTheContractStatusForMissingRoundUnfrozenInputsAndUnavailableFacts() throws Exception {
        String admin = bearer("ROLE_ADMIN", "enrollment:write");
        when(allocation.draw(7, "demo-user")).thenThrow(
                new FirstRoundAllocation.Rejected(FirstRoundAllocation.Failure.ROUND_NOT_FOUND),
                new FirstRoundAllocation.Rejected(FirstRoundAllocation.Failure.ROUND_NOT_FROZEN),
                new FirstRoundAllocation.Rejected(FirstRoundAllocation.Failure.INPUT_UNAVAILABLE));
        for (int expected : List.of(404, 409, 503)) {
            mvc.perform(post(ADMIN + "/draw").header("Authorization", admin))
                    .andExpect(status().is(expected)).andExpect(jsonPath("$.traceId").isNotEmpty());
        }
    }

    @Test
    void studentsCanReadOnlyTheirBoundIdentity() throws Exception {
        String student = bearer("ROLE_STUDENT", "enrollment:read");
        mvc.perform(get(RESULT).header("Authorization", student)).andExpect(status().isForbidden());
        when(identities.findStudentId("demo-user")).thenReturn(OptionalLong.of(93));
        when(allocation.results(7, 93)).thenReturn(new FirstRoundAllocation.StudentResults(7, 8, false, List.of()));
        mvc.perform(get(RESULT).param("studentId", "99").header("Authorization", student))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.published").value(false))
                .andExpect(jsonPath("$.data.outcomes").isEmpty());
        verify(allocation).results(7, 93);
        mvc.perform(get(ADMIN + "/handoff").header("Authorization", student)).andExpect(status().isForbidden());
    }

    @Test
    void adminReadPaginationHasBoundedPositiveLimit() throws Exception {
        String admin = bearer("ROLE_ADMIN", "enrollment:read");
        for (String route : List.of("/preview", "/handoff", "/classes/5/winners")) {
            mvc.perform(get(ADMIN + route).param("limit", "501").header("Authorization", admin))
                    .andExpect(status().isBadRequest());
            mvc.perform(get(ADMIN + route).param("after", "-1").header("Authorization", admin))
                    .andExpect(status().isBadRequest());
            mvc.perform(get(ADMIN + route).header("Authorization", admin)).andExpect(status().isOk());
        }
        verify(allocation).preview(7, 0, 100);
        verify(allocation).handoff(7, 0, 100);
        verify(allocation).winners(7, 5, 0, 100);
    }
}
