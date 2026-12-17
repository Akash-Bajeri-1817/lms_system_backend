package com.lms.progress.controller;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lms.assessment.entity.Option;
import com.lms.assessment.entity.Question;
import com.lms.assessment.entity.Quiz;
import com.lms.assessment.repository.QuizRepository;
import com.lms.course.entity.Course;
import com.lms.course.entity.CourseStatus;
import com.lms.course.entity.Lesson;
import com.lms.course.entity.LessonType;
import com.lms.course.entity.Module;
import com.lms.course.repository.CourseRepository;
import com.lms.course.repository.LessonRepository;
import com.lms.course.repository.ModuleRepository;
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
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;

import java.math.BigDecimal;
import java.net.URI;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ProgressIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private CourseRepository courseRepository;
    @Autowired private ModuleRepository moduleRepository;
    @Autowired private LessonRepository lessonRepository;
    @Autowired private QuizRepository quizRepository;
    @Autowired private EnrollmentRepository enrollmentRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JwtService jwtService;

    @MockitoBean private S3Client s3Client;
    @MockitoBean private S3Presigner s3Presigner;
    @MockitoBean private RazorpayGateway razorpayGateway;
    @MockitoBean private CourseSearchRepository courseSearchRepository;
    @MockitoBean private ElasticsearchClient elasticsearchClient;
    @MockitoBean private EmailService emailService;

    private String enrolledToken;
    private String droppedToken;
    private String otherStudentToken;
    private Course course;
    private Lesson lesson1;
    private Lesson lesson2;
    private Quiz quiz;
    private Long correctOptionId;

    @BeforeEach
    void setUp() throws Exception {
        User instructor = getOrCreate("prog-inst@lms.com", Role.INSTRUCTOR, "Inst");
        User enrolled = getOrCreate("prog-enrolled@lms.com", Role.STUDENT, "Enrolled");
        User dropped = getOrCreate("prog-dropped@lms.com", Role.STUDENT, "Dropped");
        User otherStudent = getOrCreate("prog-other@lms.com", Role.STUDENT, "Other");

        enrolledToken = jwtService.generateToken(enrolled);
        droppedToken = jwtService.generateToken(dropped);
        otherStudentToken = jwtService.generateToken(otherStudent);

        course = courseRepository.findBySlug("progress-cert-course").orElseGet(() ->
                courseRepository.save(Course.builder()
                        .title("Progress & Certificates Course")
                        .slug("progress-cert-course")
                        .status(CourseStatus.PUBLISHED)
                        .price(BigDecimal.ZERO)
                        .instructor(instructor)
                        .build()));

        Module module = moduleRepository.findByCourseIdOrderByPositionAsc(course.getId()).stream()
                .findFirst()
                .orElseGet(() -> moduleRepository.save(Module.builder()
                        .course(course).title("Module 1").position(1).build()));

        var lessons = lessonRepository.findByModuleIdOrderByPositionAsc(module.getId());
        if (lessons.isEmpty()) {
            lesson1 = lessonRepository.save(Lesson.builder()
                    .module(module).title("Lesson 1").type(LessonType.VIDEO).position(1).build());
            lesson2 = lessonRepository.save(Lesson.builder()
                    .module(module).title("Lesson 2").type(LessonType.ARTICLE).position(2).build());
        } else {
            lesson1 = lessons.get(0);
            lesson2 = lessons.get(1);
        }

        var existingQuizzes = quizRepository.findByCourseIdAndPublishedTrueOrderByCreatedAtDesc(course.getId());
        if (existingQuizzes.isEmpty()) {
            Quiz q = Quiz.builder()
                    .course(course).title("Final Exam").passingScore(50).totalMarks(2).published(true).build();
            Question qn = Question.builder().quiz(q).questionText("Pass?").marks(2).position(0).build();
            Option right = Option.builder().question(qn).optionText("Yes").correct(true).build();
            Option wrong = Option.builder().question(qn).optionText("No").correct(false).build();
            qn.setOptions(List.of(right, wrong));
            q.setQuestions(List.of(qn));
            quiz = quizRepository.save(q);
        } else {
            quiz = existingQuizzes.get(0);
        }
        correctOptionId = quiz.getQuestions().get(0).getOptions().stream()
                .filter(Option::isCorrect).findFirst().orElseThrow().getId();

        enrollmentRepository.findByStudentIdAndCourseId(enrolled.getId(), course.getId())
                .orElseGet(() -> enrollmentRepository.save(Enrollment.builder()
                        .student(enrolled).course(course).status(EnrollmentStatus.ACTIVE).build()));

        enrollmentRepository.findByStudentIdAndCourseId(dropped.getId(), course.getId())
                .orElseGet(() -> enrollmentRepository.save(Enrollment.builder()
                        .student(dropped).course(course).status(EnrollmentStatus.DROPPED).build()));

        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().build());

        PresignedGetObjectRequest presigned = mock(PresignedGetObjectRequest.class);
        when(presigned.url()).thenReturn(URI.create("http://localhost:9000/signed-cert.pdf").toURL());
        when(s3Presigner.presignGetObject(any(GetObjectPresignRequest.class))).thenReturn(presigned);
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
    void progressTrackingQuizGateAndCertificateLifecycleWorkEndToEnd() throws Exception {
        // 1. Validation & enrollment guards
        mockMvc.perform(post("/api/progress/lessons/" + lesson1.getId())
                        .header("Authorization", "Bearer " + enrolledToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"watchedSeconds\": -5, \"completed\": true}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/progress/lessons/" + lesson1.getId())
                        .header("Authorization", "Bearer " + droppedToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"watchedSeconds\": 60, \"completed\": true}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/progress/courses/" + course.getId())
                        .header("Authorization", "Bearer " + otherStudentToken))
                .andExpect(status().isForbidden());

        // 2. Complete all lessons (100% lessons), but published quiz not passed yet -> no certificate
        mockMvc.perform(post("/api/progress/lessons/" + lesson1.getId())
                        .header("Authorization", "Bearer " + enrolledToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"watchedSeconds\": 120, \"completed\": true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.completed").value(true));

        mockMvc.perform(post("/api/progress/lessons/" + lesson2.getId())
                        .header("Authorization", "Bearer " + enrolledToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"watchedSeconds\": 30, \"completed\": true}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/progress/courses/" + course.getId())
                        .header("Authorization", "Bearer " + enrolledToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.progressPercentage").value(100.0))
                .andExpect(jsonPath("$.data.allQuizzesPassed").value(false))
                .andExpect(jsonPath("$.data.courseCompleted").value(false))
                .andExpect(jsonPath("$.data.certificate").value(nullValue()));

        // 3. Pass the published quiz -> QuizPassedEvent automatically issues certificate
        Long qId = quiz.getQuestions().get(0).getId();
        mockMvc.perform(post("/api/quizzes/" + quiz.getId() + "/submit")
                        .header("Authorization", "Bearer " + enrolledToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("answers", Map.of(qId, correctOptionId)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.passed").value(true));

        MvcResult progressRes = mockMvc.perform(get("/api/progress/courses/" + course.getId())
                        .header("Authorization", "Bearer " + enrolledToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.allQuizzesPassed").value(true))
                .andExpect(jsonPath("$.data.courseCompleted").value(true))
                .andExpect(jsonPath("$.data.certificate.certificateNumber").isNotEmpty())
                .andReturn();

        JsonNode progressJson = objectMapper.readTree(progressRes.getResponse().getContentAsString());
        String certNumber = progressJson.path("data").path("certificate").path("certificateNumber").asText();

        // 4. Certificates list, public verify, owner download, and non-owner 403
        mockMvc.perform(get("/api/progress/certificates")
                        .header("Authorization", "Bearer " + enrolledToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)));

        mockMvc.perform(get("/api/progress/certificates/verify/" + certNumber))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.certificateNumber").value(certNumber));

        mockMvc.perform(get("/api/progress/certificates/verify/INVALID-CERT"))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/progress/certificates/" + certNumber + "/download")
                        .header("Authorization", "Bearer " + otherStudentToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/progress/certificates/" + certNumber + "/download")
                        .header("Authorization", "Bearer " + enrolledToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.downloadUrl").value("http://localhost:9000/signed-cert.pdf"));

        // 5. Completed course enrollment cannot be dropped (400)
        mockMvc.perform(delete("/api/enrollments/drop/" + course.getId())
                        .header("Authorization", "Bearer " + enrolledToken))
                .andExpect(status().isBadRequest());
    }
}
