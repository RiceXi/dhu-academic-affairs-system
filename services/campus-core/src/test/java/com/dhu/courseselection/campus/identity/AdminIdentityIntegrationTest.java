package com.dhu.courseselection.campus.identity;

import com.dhu.courseselection.campus.repository.UserAccountRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AdminIdentityIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserAccountRepository users;

    @Autowired
    private AdminIdentityService identityService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    void adminCanCreateReadAndUpdateUserWithoutExposingCredentials() throws Exception {
        String token = adminToken();
        MvcResult created = mockMvc.perform(post("/api/v1/admin/identity/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username":"teacher.one",
                                  "displayName":"Teacher One",
                                  "password":"TeacherPassword123!",
                                  "enabled":true,
                                  "roleCodes":["TEACHER"]
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.username").value("teacher.one"))
                .andExpect(jsonPath("$.data.roles", hasSize(1)))
                .andExpect(jsonPath("$.data.roles[0].code").value("TEACHER"))
                .andExpect(jsonPath("$.data.password").doesNotExist())
                .andExpect(jsonPath("$.data.passwordHash").doesNotExist())
                .andReturn();
        long userId = objectMapper.readTree(created.getResponse().getContentAsString())
                .at("/data/id").asLong();

        mockMvc.perform(patch("/api/v1/admin/identity/users/{userId}", userId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "displayName":"Teacher Updated",
                                  "enabled":true,
                                  "roleCodes":["teacher","STUDENT"]
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.displayName").value("Teacher Updated"))
                .andExpect(jsonPath("$.data.roles", hasSize(2)))
                .andExpect(jsonPath("$.data.roles[0].code").value("STUDENT"))
                .andExpect(jsonPath("$.data.roles[1].code").value("TEACHER"));

        mockMvc.perform(get("/api/v1/admin/identity/users/{userId}", userId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value("teacher.one"));

        mockMvc.perform(get("/api/v1/admin/identity/roles")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(3)));

        mockMvc.perform(get("/api/v1/admin/audit-logs")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].action", hasItem("IDENTITY_USER_CREATE")))
                .andExpect(jsonPath("$.data[*].action", hasItem("IDENTITY_USER_UPDATE")));
    }

    @Test
    void passwordResetAndDisableRevokeRefreshTokens() throws Exception {
        String token = adminToken();
        long userId = createUser(token, "credential.user", "CredentialPassword123!");
        JsonNode login = loginTokens("credential.user", "CredentialPassword123!");
        String refreshToken = login.at("/data/refreshToken").asText();

        mockMvc.perform(put("/api/v1/admin/identity/users/{userId}/password", userId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"password":"ReplacementPassword123!"}
                                """))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new com.dhu.courseselection.campus.auth.AuthDtos.RefreshTokenRequest(refreshToken)
                        )))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"credential.user","password":"CredentialPassword123!"}
                                """))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"credential.user","password":"ReplacementPassword123!"}
                                """))
                .andExpect(status().isOk());

        JsonNode replacementLogin = loginTokens("credential.user", "ReplacementPassword123!");
        String replacementRefresh = replacementLogin.at("/data/refreshToken").asText();
        mockMvc.perform(patch("/api/v1/admin/identity/users/{userId}", userId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"displayName":"Credential User","enabled":false,"roleCodes":["STUDENT"]}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false));
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new com.dhu.courseselection.campus.auth.AuthDtos.RefreshTokenRequest(replacementRefresh)
                        )))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void duplicateUnknownRoleAndInvalidPasswordAreRejected() throws Exception {
        String token = adminToken();
        mockMvc.perform(post("/api/v1/admin/identity/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username":"admin",
                                  "displayName":"Duplicate",
                                  "password":"ValidPassword123!",
                                  "enabled":true,
                                  "roleCodes":["ADMIN"]
                                }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDENTITY_USERNAME_CONFLICT"));

        mockMvc.perform(post("/api/v1/admin/identity/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username":"unknown.role",
                                  "displayName":"Unknown Role",
                                  "password":"ValidPassword123!",
                                  "enabled":true,
                                  "roleCodes":["NOT_A_ROLE"]
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDENTITY_ROLE_INVALID"));

        mockMvc.perform(post("/api/v1/admin/identity/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username":"short.password",
                                  "displayName":"Short Password",
                                  "password":"short",
                                  "enabled":true,
                                  "roleCodes":["STUDENT"]
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_400"));

        mockMvc.perform(post("/api/v1/admin/identity/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username":"Upper.Case",
                                  "displayName":"Upper Case",
                                  "password":"ValidPassword123!",
                                  "enabled":true,
                                  "roleCodes":["STUDENT"]
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_400"));
    }

    @Test
    void oversizedUtf8PasswordIsRejectedAsValidationError() throws Exception {
        String token = adminToken();
        String body = objectMapper.writeValueAsString(Map.of(
                "username", "multibyte.password",
                "displayName", "Multibyte Password",
                "password", "密".repeat(25),
                "enabled", true,
                "roleCodes", Set.of("STUDENT")
        ));
        mockMvc.perform(post("/api/v1/admin/identity/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_400"));
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentProfileUpdateAndPasswordResetPreserveBothChanges() throws Exception {
        AdminIdentityDtos.UserView created = identityService.createUser(
                "admin",
                new AdminIdentityDtos.CreateUserRequest(
                        "concurrent.user",
                        "Concurrent User",
                        "ConcurrentPassword123!",
                        true,
                        Set.of("STUDENT")
                )
        );
        try {
            CyclicBarrier start = new CyclicBarrier(2);
            try (var pool = Executors.newFixedThreadPool(2)) {
                var update = pool.submit(() -> {
                    start.await();
                    return identityService.updateUser(
                            "admin",
                            created.id(),
                            new AdminIdentityDtos.UpdateUserRequest(
                                    "Concurrent User",
                                    false,
                                    Set.of("STUDENT")
                            )
                    );
                });
                var reset = pool.submit(() -> {
                    start.await();
                    identityService.resetPassword(
                            "admin",
                            created.id(),
                            new AdminIdentityDtos.ResetPasswordRequest("ReplacementPassword123!")
                    );
                    return null;
                });
                update.get(10, TimeUnit.SECONDS);
                reset.get(10, TimeUnit.SECONDS);
            }

            var stored = users.findByUsername("concurrent.user").orElseThrow();
            assertThat(stored.isEnabled()).isFalse();
            assertThat(passwordEncoder.matches("ReplacementPassword123!", stored.getPasswordHash())).isTrue();
        } finally {
            users.deleteById(created.id());
        }
    }

    @Test
    void lastEnabledAdminCannotBeDisabledOrDemoted() throws Exception {
        String token = adminToken();
        long adminId = users.findByUsername("admin").orElseThrow().getId();

        mockMvc.perform(patch("/api/v1/admin/identity/users/{userId}", adminId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"displayName":"System Administrator","enabled":false,"roleCodes":["ADMIN"]}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDENTITY_LAST_ADMIN"));

        mockMvc.perform(patch("/api/v1/admin/identity/users/{userId}", adminId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"displayName":"System Administrator","enabled":true,"roleCodes":["STUDENT"]}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDENTITY_LAST_ADMIN"));
    }

    @Test
    void studentCannotReadOrModifyIdentityAdministration() throws Exception {
        String token = login("student", "StudentTest123!");
        mockMvc.perform(get("/api/v1/admin/identity/users")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_403"));
        mockMvc.perform(post("/api/v1/admin/identity/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username":"forbidden.user",
                                  "displayName":"Forbidden",
                                  "password":"ValidPassword123!",
                                  "enabled":true,
                                  "roleCodes":["STUDENT"]
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_403"));
    }

    private long createUser(String token, String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/admin/identity/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username":"%s",
                                  "displayName":"Synthetic User",
                                  "password":"%s",
                                  "enabled":true,
                                  "roleCodes":["STUDENT"]
                                }
                                """.formatted(username, password)))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).at("/data/id").asLong();
    }

    private String adminToken() throws Exception {
        return login("admin", "AdminTest123!");
    }

    private String login(String username, String password) throws Exception {
        return loginTokens(username, password).at("/data/accessToken").asText();
    }

    private JsonNode loginTokens(String username, String password) throws Exception {
        String response = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new com.dhu.courseselection.campus.auth.AuthDtos.LoginRequest(username, password)
                        )))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return objectMapper.readTree(response);
    }
}
