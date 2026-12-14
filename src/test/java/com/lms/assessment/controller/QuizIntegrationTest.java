package com.lms.assessment.controller;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lms.course.entity.Course;
import com.lms.course.entity.CourseStatus;
import com.lms.course.repository.CourseRepository;
import com.lms.enrollment.entity.Enrollment;
import com.lms.enrollment.entity.EnrollmentStatus;
import com.lms.enrollment.repository.EnrollmentRepository;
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
import org.springframework.test.web.servlet.MvcResult;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class QuizIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private CourseRepository courseRepository;
    @Autowired private EnrollmentRepository enrollmentRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JwtService jwtService;

    @MockitoBean private S3Client s3Client;
    @MockitoBean private S3Presigner s3Presigner;
    @MockitoBean private RazorpayGateway razorpayGateway;
    @MockitoBean private CourseSearchRepository courseSearchRepository;
    @MockitoBean private ElasticsearchClient elasticsearchClient;
    @MockitoBean private EmailService emailService;

    private String ownerToken;
    private String otherInstructorToken;
    private String enrolledToken;
    private String droppedToken;
    private String unenrolledToken;
    private Course course;

    @BeforeEach
    void setUp() {
        User owner = getOrCreate("quiz-owner@lms.com", Role.INSTRUCTOR, "Owner");
        User otherInst = getOrCreate("quiz-other@lms.com", Role.INSTRUCTOR, "Other");
        User enrolled = getOrCreate("quiz-enrolled@lms.com", Role.STUDENT, "Enrolled");
        User dropped = getOrCreate("quiz-dropped@lms.com", Role.STUDENT, "Dropped");
        User unenrolled = getOrCreate("quiz-outsider@lms.com", Role.STUDENT, "Outsider");

        ownerToken = jwtService.generateToken(owner);
        otherInstructorToken = jwtService.generateToken(otherInst);
        enrolledToken = jwtService.generateToken(enrolled);
        droppedToken = jwtService.generateToken(dropped);
        unenrolledToken = jwtService.generateToken(unenrolled);

        course = courseRepository.findBySlug("quiz-integration-course").orElseGet(() ->
                courseRepository.save(Course.builder()
                        .title("Quiz Integration Course")
                        .slug("quiz-integration-course")
                        .status(CourseStatus.PUBLISHED)
                        .price(BigDecimal.ZERO)
                        .instructor(owner)
                        .build()));

        enrollmentRepository.findByStudentIdAndCourseId(enrolled.getId(), course.getId())
                .orElseGet(() -> enrollmentRepository.save(Enrollment.builder()
                        .student(enrolled).course(course).status(EnrollmentStatus.ACTIVE).build()));

        enrollmentRepository.findByStudentIdAndCourseId(dropped.getId(), course.getId())
                .orElseGet(() -> enrollmentRepository.save(Enrollment.builder()
                        .student(dropped).course(course).status(EnrollmentStatus.DROPPED).build()));
    }

    private User getOrCreate(String email, Role role, String firstName) {
        return userRepository.findByEmailIgnoreCase(email).orElseGet(() ->
                userRepository.save(User.builder()
                        .email(email)
                        .password(passwordEncoder.encode("Password123!"))
                        .firstName(firstName)
                        .lastName("Tester")
                        .role(role)
                        .enabled(true)
                        .build()));
    }

    @Test
    void fullQuizLifecycle_authoringValidationOwnershipEnrollmentGradingAndLockout() throws Exception {
        // 1. Nested validation rejects invalid inner question / options
        Map<String, Object> invalidPayload = Map.of(
                "title", "Invalid Quiz",
                "passingScore", 120,
                "questions", List.of(Map.of(
                        "questionText", "",
                        "marks", 0,
                        "options", List.of(Map.of("optionText", "Only one", "correct", true))
                ))
        );
        mockMvc.perform(post("/api/quizzes/course/" + course.getId())
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidPayload)))
                .andExpect(status().isBadRequest());

        // 2. Non-owner instructor cannot create a quiz
        Map<String, Object> createPayload = quizPayload("Week 1 Quiz", 50);
        mockMvc.perform(post("/api/quizzes/course/" + course.getId())
                        .header("Authorization", "Bearer " + otherInstructorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createPayload)))
                .andExpect(status().isForbidden());

        // 3. Owner creates quiz -> 201 Created (draft)
        MvcResult createRes = mockMvc.perform(post("/api/quizzes/course/" + course.getId())
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createPayload)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.published").value(false))
                .andExpect(jsonPath("$.data.totalMarks").value(5))
                .andReturn();
        long quizId = objectMapper.readTree(createRes.getResponse().getContentAsString())
                .path("data").path("id").asLong();

        // 4. Enrolled student cannot take unpublished quiz; owner can update it
        mockMvc.perform(get("/api/quizzes/" + quizId + "/take")
                        .header("Authorization", "Bearer " + enrolledToken))
                .andExpect(status().isBadRequest());

        Map<String, Object> updatePayload = quizPayload("Week 1 Quiz Updated", 60);
        mockMvc.perform(put("/api/quizzes/" + quizId)
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updatePayload)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("Week 1 Quiz Updated"));

        // 5. Publish quiz (non-owner rejected, owner succeeds; duplicate publish -> 409)
        mockMvc.perform(patch("/api/quizzes/" + quizId + "/publish")
                        .header("Authorization", "Bearer " + otherInstructorToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(patch("/api/quizzes/" + quizId + "/publish")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.published").value(true));

        mockMvc.perform(patch("/api/quizzes/" + quizId + "/publish")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isConflict());

        // 6. Unenrolled & DROPPED students are blocked from listing and taking
        mockMvc.perform(get("/api/quizzes/course/" + course.getId())
                        .header("Authorization", "Bearer " + unenrolledToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/quizzes/" + quizId + "/take")
                        .header("Authorization", "Bearer " + droppedToken))
                .andExpect(status().isForbidden());

        // 7. Enrolled student lists course quizzes (questions hidden) and takes quiz (correct=null)
        mockMvc.perform(get("/api/quizzes/course/" + course.getId())
                        .header("Authorization", "Bearer " + enrolledToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].questions").value(nullValue()));

        MvcResult takeRes = mockMvc.perform(get("/api/quizzes/" + quizId + "/take")
                        .header("Authorization", "Bearer " + enrolledToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.questions", hasSize(2)))
                .andExpect(jsonPath("$.data.questions[0].options[0].correct").value(nullValue()))
                .andReturn();

        JsonNode takeQuestions = objectMapper.readTree(takeRes.getResponse().getContentAsString())
                .path("data").path("questions");
        long q1Id = takeQuestions.get(0).path("id").asLong();
        long q1CorrectOptId = takeQuestions.get(0).path("options").get(0).path("id").asLong();

        // 8. Owner review shows correct flags
        mockMvc.perform(get("/api/quizzes/" + quizId + "/review")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.questions[0].options[0].correct").value(true));

        // 9. Enrolled student submits -> graded with answer breakdown (3/5 = 60% -> passed)
        mockMvc.perform(post("/api/quizzes/" + quizId + "/submit")
                        .header("Authorization", "Bearer " + enrolledToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("answers", Map.of(q1Id, q1CorrectOptId)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.score").value(3))
                .andExpect(jsonPath("$.data.totalMarks").value(5))
                .andExpect(jsonPath("$.data.passed").value(true))
                .andExpect(jsonPath("$.data.answers", hasSize(2)))
                .andExpect(jsonPath("$.data.answers[0].correct").value(true))
                .andExpect(jsonPath("$.data.answers[1].selectedOptionId").value(nullValue()));

        // 10. Re-submission, editing, and deleting after submission are rejected with 409
        mockMvc.perform(post("/api/quizzes/" + quizId + "/submit")
                        .header("Authorization", "Bearer " + enrolledToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("answers", Map.of()))))
                .andExpect(status().isConflict());

        mockMvc.perform(delete("/api/quizzes/" + quizId)
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isConflict());

        // 11. My-result and instructor paginated results work
        mockMvc.perform(get("/api/quizzes/" + quizId + "/my-result")
                        .header("Authorization", "Bearer " + enrolledToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.answers", hasSize(2)));

        mockMvc.perform(get("/api/quizzes/" + quizId + "/results")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content[0].studentEmail").value("quiz-enrolled@lms.com"));

        // 12. Unused draft quiz CAN be deleted by owner
        MvcResult draftRes = mockMvc.perform(post("/api/quizzes/course/" + course.getId())
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(quizPayload("Temp Draft", 50))))
                .andExpect(status().isCreated())
                .andReturn();
        long draftId = objectMapper.readTree(draftRes.getResponse().getContentAsString())
                .path("data").path("id").asLong();

        mockMvc.perform(delete("/api/quizzes/" + draftId)
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk());
    }

    private Map<String, Object> quizPayload(String title, int passingScore) {
        return Map.of(
                "title", title,
                "description", "Quiz description",
                "passingScore", passingScore,
                "timeLimit", 15,
                "questions", List.of(
                        Map.of(
                                "questionText", "What is Spring Boot?",
                                "marks", 3,
                                "options", List.of(
                                        Map.of("optionText", "Java framework", "correct", true),
                                        Map.of("optionText", "Database engine", "correct", false)
                                )
                        ),
                        Map.of(
                                "questionText", "Which port is HTTP?",
                                "marks", 2,
                                "options", List.of(
                                        Map.of("optionText", "80", "correct", true),
                                        Map.of("optionText", "22", "correct", false)
                                )
                        )
                )
        );
    }
}
