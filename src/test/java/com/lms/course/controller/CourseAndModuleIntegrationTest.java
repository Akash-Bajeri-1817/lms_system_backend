package com.lms.course.controller;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lms.course.entity.Course;
import com.lms.course.repository.CourseRepository;
import com.lms.enrollment.entity.Enrollment;
import com.lms.enrollment.entity.EnrollmentStatus;
import com.lms.enrollment.repository.EnrollmentRepository;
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

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CourseAndModuleIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private CourseRepository courseRepository;
    @Autowired private EnrollmentRepository enrollmentRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JwtService jwtService;

    @MockitoBean private CourseSearchRepository courseSearchRepository;
    @MockitoBean private ElasticsearchClient elasticsearchClient;
    @MockitoBean private S3Client s3Client;
    @MockitoBean private S3Presigner s3Presigner;
    @MockitoBean private EmailService emailService;

    private String instructorAToken;
    private String instructorBToken;
    private String studentToken;
    private User student;

    @BeforeEach
    void setUpUsers() {
        User instructorA = getOrCreateUser("inst-a@lms.com", Role.INSTRUCTOR, "Alice", "Instructor");
        User instructorB = getOrCreateUser("inst-b@lms.com", Role.INSTRUCTOR, "Bob", "Instructor");
        student = getOrCreateUser("learner@lms.com", Role.STUDENT, "Charlie", "Learner");

        instructorAToken = jwtService.generateToken(instructorA);
        instructorBToken = jwtService.generateToken(instructorB);
        studentToken = jwtService.generateToken(student);
    }

    private User getOrCreateUser(String email, Role role, String firstName, String lastName) {
        return userRepository.findByEmailIgnoreCase(email).orElseGet(() ->
                userRepository.save(User.builder()
                        .email(email)
                        .password(passwordEncoder.encode("Password123!"))
                        .firstName(firstName)
                        .lastName(lastName)
                        .role(role)
                        .enabled(true)
                        .build()));
    }

    @Test
    void fullCourseAndCurriculumLifecycle_enforcesRbacOwnershipVisibilityAndDeleteProtection() throws Exception {
        // 1. Student cannot create a course
        mockMvc.perform(post("/api/courses")
                        .header("Authorization", "Bearer " + studentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "Unauthorized Course",
                                "price", 100
                        ))))
                .andExpect(status().isForbidden());

        // 2. Instructor A creates a draft course
        MvcResult createResult = mockMvc.perform(post("/api/courses")
                        .header("Authorization", "Bearer " + instructorAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "Spring Boot Mastery",
                                "description", "Complete backend guide",
                                "price", 499.00
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andReturn();

        JsonNode createdData = objectMapper.readTree(createResult.getResponse().getContentAsString()).get("data");
        long courseId = createdData.get("id").asLong();
        String slug = createdData.get("slug").asText();

        // 3. Draft course is hidden from anonymous/student users, visible to Instructor A
        mockMvc.perform(get("/api/courses/" + courseId))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/courses/my")
                        .header("Authorization", "Bearer " + instructorAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].id").value(courseId));

        // 4. Instructor B cannot modify Instructor A's course or add modules
        mockMvc.perform(put("/api/courses/" + courseId)
                        .header("Authorization", "Bearer " + instructorBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "Hacked",
                                "price", 0
                        ))))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/modules/course/" + courseId)
                        .header("Authorization", "Bearer " + instructorBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("title", "Rogue Module"))))
                .andExpect(status().isForbidden());

        // 5. Instructor A adds 2 modules and 2 lessons (1 free preview, 1 paid)
        MvcResult mod1Res = mockMvc.perform(post("/api/modules/course/" + courseId)
                        .header("Authorization", "Bearer " + instructorAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("title", "Module 1"))))
                .andExpect(status().isCreated())
                .andReturn();
        long mod1Id = objectMapper.readTree(mod1Res.getResponse().getContentAsString()).get("data").get("id").asLong();

        MvcResult mod2Res = mockMvc.perform(post("/api/modules/course/" + courseId)
                        .header("Authorization", "Bearer " + instructorAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("title", "Module 2"))))
                .andExpect(status().isCreated())
                .andReturn();
        long mod2Id = objectMapper.readTree(mod2Res.getResponse().getContentAsString()).get("data").get("id").asLong();

        mockMvc.perform(post("/api/modules/" + mod1Id + "/lessons")
                        .header("Authorization", "Bearer " + instructorAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "Free Intro",
                                "contentUrl", "videos/free.m3u8",
                                "type", "VIDEO",
                                "duration", 120,
                                "free", true
                        ))))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/modules/" + mod1Id + "/lessons")
                        .header("Authorization", "Bearer " + instructorAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "Paid Deep Dive",
                                "contentUrl", "videos/paid.m3u8",
                                "type", "VIDEO",
                                "duration", 600,
                                "free", false
                        ))))
                .andExpect(status().isCreated());

        // 6. Reorder modules (mod2 first, mod1 second)
        mockMvc.perform(patch("/api/modules/course/" + courseId + "/reorder")
                        .header("Authorization", "Bearer " + instructorAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("orderedIds", List.of(mod2Id, mod1Id)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(mod2Id))
                .andExpect(jsonPath("$.data[1].id").value(mod1Id));

        // 7. Publish course -> public slug & curriculum show free lesson URL but hide paid lesson URL
        mockMvc.perform(patch("/api/courses/" + courseId + "/publish")
                        .header("Authorization", "Bearer " + instructorAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PUBLISHED"));

        mockMvc.perform(get("/api/courses/slug/" + slug))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalModules").value(2))
                .andExpect(jsonPath("$.data.totalLessons").value(2))
                .andExpect(jsonPath("$.data.modules[1].lessons[0].contentUrl").value("videos/free.m3u8"))
                .andExpect(jsonPath("$.data.modules[1].lessons[1].contentUrl").doesNotExist());

        // 8. Course with enrollment cannot be hard-deleted (409 Conflict), must be archived instead
        Course persistedCourse = courseRepository.findById(courseId).orElseThrow();
        enrollmentRepository.save(Enrollment.builder()
                .student(student)
                .course(persistedCourse)
                .status(EnrollmentStatus.ACTIVE)
                .build());

        mockMvc.perform(delete("/api/courses/" + courseId)
                        .header("Authorization", "Bearer " + instructorAToken))
                .andExpect(status().isConflict());

        mockMvc.perform(patch("/api/courses/" + courseId + "/archive")
                        .header("Authorization", "Bearer " + instructorAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ARCHIVED"));

        // 9. Unused draft course can be deleted cleanly
        MvcResult unusedRes = mockMvc.perform(post("/api/courses")
                        .header("Authorization", "Bearer " + instructorAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "Disposable Course",
                                "price", BigDecimal.ZERO
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        long unusedId = objectMapper.readTree(unusedRes.getResponse().getContentAsString()).get("data").get("id").asLong();

        mockMvc.perform(delete("/api/courses/" + unusedId)
                        .header("Authorization", "Bearer " + instructorAToken))
                .andExpect(status().isOk());
    }
}
