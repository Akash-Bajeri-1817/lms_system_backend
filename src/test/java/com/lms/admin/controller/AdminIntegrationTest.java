package com.lms.admin.controller;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.lms.notification.service.EmailService;
import com.lms.payment.service.RazorpayGateway;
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
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AdminIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JwtService jwtService;

    @MockitoBean private S3Client s3Client;
    @MockitoBean private S3Presigner s3Presigner;
    @MockitoBean private RazorpayGateway razorpayGateway;
    @MockitoBean private CourseSearchRepository courseSearchRepository;
    @MockitoBean private ElasticsearchClient elasticsearchClient;
    @MockitoBean private EmailService emailService;

    private User admin;
    private User targetStudent;
    private String adminToken;
    private String studentToken;

    @BeforeEach
    void setUp() {
        admin = getOrCreate("adm-mod9@lms.com", Role.ADMIN, "Admin");
        targetStudent = getOrCreate("stud-mod9@lms.com", Role.STUDENT, "Target");
        if (!targetStudent.isEnabled()) {
            targetStudent.setEnabled(true);
            targetStudent = userRepository.save(targetStudent);
        }

        adminToken = jwtService.generateToken(admin);
        studentToken = jwtService.generateToken(targetStudent);
    }

    private User getOrCreate(String email, Role role, String firstName) {
        return userRepository.findByEmailIgnoreCase(email).orElseGet(() ->
                userRepository.save(User.builder()
                        .email(email)
                        .password(passwordEncoder.encode("Password123!"))
                        .firstName(firstName)
                        .lastName("Mod9")
                        .role(role)
                        .enabled(true)
                        .build()));
    }

    @Test
    void adminEndpointsEnforceRoleFetchAnalyticsModerateUsersAndRecordAuditLogs() throws Exception {
        // Non-admin blocked across all admin routes
        mockMvc.perform(get("/api/admin/analytics")
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/admin/users")
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isForbidden());

        // Admin views platform analytics
        mockMvc.perform(get("/api/admin/analytics")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalUsers").value(greaterThanOrEqualTo(2)));

        // Admin lists filtered users
        mockMvc.perform(get("/api/admin/users")
                        .param("role", "STUDENT")
                        .param("enabled", "true")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(greaterThanOrEqualTo(1)));

        // Admin cannot disable self (400)
        mockMvc.perform(patch("/api/admin/users/" + admin.getId() + "/status")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\": false, \"reason\": \"self\"}"))
                .andExpect(status().isBadRequest());

        // Admin disables student -> student blocked -> audit log recorded -> admin re-enables
        mockMvc.perform(patch("/api/admin/users/" + targetStudent.getId() + "/status")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\": false, \"reason\": \"Abuse report\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false));

        mockMvc.perform(get("/api/enrollments/my")
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/admin/audit-logs")
                        .param("action", "USER_DISABLED")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].targetId").value(targetStudent.getId()));

        mockMvc.perform(patch("/api/admin/users/" + targetStudent.getId() + "/status")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\": true, \"reason\": \"Restored\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(true));
    }
}
