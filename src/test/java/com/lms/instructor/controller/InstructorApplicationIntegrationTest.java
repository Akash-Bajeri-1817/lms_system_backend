package com.lms.instructor.controller;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lms.notification.service.EmailService;
import com.lms.search.repository.CourseSearchRepository;
import com.lms.user.entity.Role;
import com.lms.user.entity.User;
import com.lms.user.repository.UserRepository;
import com.lms.user.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.util.Map;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class InstructorApplicationIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JwtService jwtService;

    @MockitoBean private CourseSearchRepository courseSearchRepository;
    @MockitoBean private ElasticsearchClient elasticsearchClient;
    @MockitoBean private S3Client s3Client;
    @MockitoBean private S3Presigner s3Presigner;
    @MockitoBean private EmailService emailService;

    private String studentToken;
    private String adminToken;

    @BeforeEach
    void setUpUsers() {
        User student = userRepository.findByEmailIgnoreCase("applicant@lms.com").orElseGet(() ->
                userRepository.save(User.builder()
                        .email("applicant@lms.com")
                        .password(passwordEncoder.encode("Password123!"))
                        .firstName("Riya")
                        .lastName("Kapoor")
                        .role(Role.STUDENT)
                        .enabled(true)
                        .build()));

        User admin = userRepository.findByEmailIgnoreCase("app-admin@lms.com").orElseGet(() ->
                userRepository.save(User.builder()
                        .email("app-admin@lms.com")
                        .password(passwordEncoder.encode("Password123!"))
                        .firstName("Admin")
                        .lastName("Reviewer")
                        .role(Role.ADMIN)
                        .enabled(true)
                        .build()));

        studentToken = jwtService.generateToken(student);
        adminToken = jwtService.generateToken(admin);
    }

    @Test
    void fullApplicationLifecycle_applyRejectReapplyApproveAndCreateCourse() throws Exception {
        String applyBody = objectMapper.writeValueAsString(Map.of(
                "expertise", "Java, Spring Boot",
                "experience", "4 years backend development",
                "reason", "Want to share practical Java projects"
        ));

        // 1. Student submits application
        MvcResult applyRes = mockMvc.perform(post("/api/instructor-applications")
                        .header("Authorization", "Bearer " + studentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(applyBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.status").value("PENDING"))
                .andReturn();

        long appId = objectMapper.readTree(applyRes.getResponse().getContentAsString())
                .get("data").get("id").asLong();

        // 2. Duplicate pending application returns 409 Conflict
        mockMvc.perform(post("/api/instructor-applications")
                        .header("Authorization", "Bearer " + studentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(applyBody))
                .andExpect(status().isConflict());

        // 3. Student views own application; cannot view admin pending queue
        mockMvc.perform(get("/api/instructor-applications/my")
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(appId));

        mockMvc.perform(get("/api/instructor-applications/pending")
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isForbidden());

        // 4. Admin sees pending application in paginated endpoints
        mockMvc.perform(get("/api/instructor-applications/pending")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].id").value(appId));

        // 5. Invalid review decisions return 400
        mockMvc.perform(patch("/api/instructor-applications/" + appId + "/review")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"PENDING\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(patch("/api/instructor-applications/" + appId + "/review")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"REJECTED\",\"rejectionReason\":\"\"}"))
                .andExpect(status().isBadRequest());

        // 6. Admin rejects with reason
        mockMvc.perform(patch("/api/instructor-applications/" + appId + "/review")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"REJECTED\",\"rejectionReason\":\"Add portfolio links\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"))
                .andExpect(jsonPath("$.data.rejectionReason").value("Add portfolio links"));

        // 7. Student re-applies after rejection (no UNIQUE(user_id) crash)
        mockMvc.perform(post("/api/instructor-applications")
                        .header("Authorization", "Bearer " + studentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "expertise", "Java 21, Spring Boot 3",
                                "experience", "5 years + GitHub portfolio",
                                "reason", "Updated with portfolio links"
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").value(appId))
                .andExpect(jsonPath("$.data.status").value("PENDING"))
                .andExpect(jsonPath("$.data.rejectionReason").doesNotExist());

        // 8. Admin approves -> role upgraded to INSTRUCTOR, re-review blocked (409)
        mockMvc.perform(patch("/api/instructor-applications/" + appId + "/review")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"));

        mockMvc.perform(patch("/api/instructor-applications/" + appId + "/review")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\"}"))
                .andExpect(status().isConflict());

        // 9. Promoted user can view /my as INSTRUCTOR and create a course
        mockMvc.perform(get("/api/instructor-applications/my")
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"));

        mockMvc.perform(post("/api/courses")
                        .header("Authorization", "Bearer " + studentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Instructor Promoted Course\",\"price\":199}"))
                .andExpect(status().isCreated());

        verify(emailService, times(2)).sendEmail(eq("applicant@lms.com"), anyString(), anyString());
    }
}
