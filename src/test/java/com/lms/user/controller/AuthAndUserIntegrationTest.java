package com.lms.user.controller;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lms.notification.service.EmailService;
import com.lms.search.repository.CourseSearchRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "application.bootstrap.admin-email=bootstrap-admin@lms.com",
        "application.bootstrap.admin-password=BootstrapAdmin123!"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthAndUserIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;

    @MockitoBean private CourseSearchRepository courseSearchRepository;
    @MockitoBean private ElasticsearchClient elasticsearchClient;
    @MockitoBean private S3Client s3Client;
    @MockitoBean private S3Presigner s3Presigner;
    @MockitoBean private EmailService emailService;

    @Test
    void fullAuthAndUserLifecycle_registerLoginRefreshProfilePasswordResetAndLogout() throws Exception {
        // 1. Register a new student
        String registerPayload = objectMapper.writeValueAsString(Map.of(
                "firstName", "Rohan",
                "lastName", "Verma",
                "email", "Rohan.Verma@Example.com",
                "password", "Password123!"
        ));

        MvcResult regResult = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.email").value("rohan.verma@example.com"))
                .andExpect(jsonPath("$.data.role").value("STUDENT"))
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.data.refreshToken").isNotEmpty())
                .andReturn();

        JsonNode regData = objectMapper.readTree(regResult.getResponse().getContentAsString()).get("data");
        String accessToken = regData.get("accessToken").asText();
        String refreshToken1 = regData.get("refreshToken").asText();

        // 2. Duplicate registration with different casing returns 409 Conflict
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerPayload))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false));

        // 3. Get and update profile via /api/users/me
        mockMvc.perform(get("/api/users/me")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email").value("rohan.verma@example.com"))
                .andExpect(jsonPath("$.data.firstName").value("Rohan"));

        mockMvc.perform(patch("/api/users/me")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "firstName", "RohanUpdated",
                                "lastName", "VermaUpdated"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.firstName").value("RohanUpdated"))
                .andExpect(jsonPath("$.data.lastName").value("VermaUpdated"));

        // 4. Refresh token rotation works and old token cannot be reused
        MvcResult refreshResult = mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", refreshToken1))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.refreshToken").isNotEmpty())
                .andReturn();

        String refreshToken2 = objectMapper.readTree(refreshResult.getResponse().getContentAsString())
                .get("data").get("refreshToken").asText();
        assertThat(refreshToken2).isNotEqualTo(refreshToken1);

        // Reuse of rotated refreshToken1 returns 401 AND revokes refreshToken2
        mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", refreshToken1))))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", refreshToken2))))
                .andExpect(status().isUnauthorized());

        // 5. Disabled seeded admin (V14) returns 403; bootstrapped admin logs in with 200
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", "admin@lms.com",
                                "password", "admin123"
                        ))))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", "bootstrap-admin@lms.com",
                                "password", "BootstrapAdmin123!"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("ADMIN"));

        // 6. Change password
        mockMvc.perform(post("/api/users/me/change-password")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "currentPassword", "Password123!",
                                "newPassword", "NewPassword456!"
                        ))))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", "rohan.verma@example.com",
                                "password", "Password123!"
                        ))))
                .andExpect(status().isUnauthorized());

        // 7. Forgot password + Reset password
        mockMvc.perform(post("/api/auth/forgot-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("email", "rohan.verma@example.com"))))
                .andExpect(status().isOk());

        ArgumentCaptor<String> bodyCaptor = ArgumentCaptor.forClass(String.class);
        verify(emailService, atLeastOnce()).sendEmail(
                eq("rohan.verma@example.com"),
                eq("Reset Your LMS Platform Password"),
                bodyCaptor.capture()
        );
        Matcher matcher = Pattern.compile("data-reset-token=\"([^\"]+)\"").matcher(bodyCaptor.getValue());
        assertThat(matcher.find()).isTrue();
        String resetToken = matcher.group(1);

        mockMvc.perform(post("/api/auth/reset-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "token", resetToken,
                                "newPassword", "FinalResetPass789!"
                        ))))
                .andExpect(status().isOk());

        // 8. Login with reset password and logout
        MvcResult finalLogin = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", "rohan.verma@example.com",
                                "password", "FinalResetPass789!"
                        ))))
                .andExpect(status().isOk())
                .andReturn();

        String finalRefreshToken = objectMapper.readTree(finalLogin.getResponse().getContentAsString())
                .get("data").get("refreshToken").asText();

        mockMvc.perform(post("/api/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", finalRefreshToken))))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", finalRefreshToken))))
                .andExpect(status().isUnauthorized());
    }
}
