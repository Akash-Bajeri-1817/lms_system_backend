package com.lms.review.controller;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.elasticsearch.core.search.HitsMetadata;
import co.elastic.clients.elasticsearch.core.search.TotalHits;
import co.elastic.clients.elasticsearch.core.search.TotalHitsRelation;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lms.course.entity.Course;
import com.lms.course.entity.CourseStatus;
import com.lms.course.repository.CourseRepository;
import com.lms.enrollment.entity.Enrollment;
import com.lms.enrollment.entity.EnrollmentStatus;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.payment.service.RazorpayGateway;
import com.lms.search.document.CourseDocument;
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

import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReviewAndSearchIntegrationTest {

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

    private String adminToken;
    private String enrolledToken;
    private String droppedToken;
    private Course publishedCourse;
    private Course draftCourse;

    @BeforeEach
    void setUp() {
        User admin = getOrCreate("rev-admin@lms.com", Role.ADMIN, "Admin");
        User inst = getOrCreate("rev-inst@lms.com", Role.INSTRUCTOR, "Inst");
        User enrolled = getOrCreate("rev-enrolled@lms.com", Role.STUDENT, "Enrolled");
        User dropped = getOrCreate("rev-dropped@lms.com", Role.STUDENT, "Dropped");

        adminToken = jwtService.generateToken(admin);
        enrolledToken = jwtService.generateToken(enrolled);
        droppedToken = jwtService.generateToken(dropped);

        publishedCourse = courseRepository.findBySlug("review-search-course").orElseGet(() ->
                courseRepository.save(Course.builder()
                        .title("Spring Search Masterclass")
                        .slug("review-search-course")
                        .status(CourseStatus.PUBLISHED)
                        .price(BigDecimal.ZERO)
                        .instructor(inst)
                        .build()));

        draftCourse = courseRepository.findBySlug("review-draft-course").orElseGet(() ->
                courseRepository.save(Course.builder()
                        .title("Hidden Draft Course")
                        .slug("review-draft-course")
                        .status(CourseStatus.DRAFT)
                        .price(BigDecimal.ZERO)
                        .instructor(inst)
                        .build()));

        enrollmentRepository.findByStudentIdAndCourseId(enrolled.getId(), publishedCourse.getId())
                .orElseGet(() -> enrollmentRepository.save(Enrollment.builder()
                        .student(enrolled).course(publishedCourse).status(EnrollmentStatus.ACTIVE).build()));

        enrollmentRepository.findByStudentIdAndCourseId(dropped.getId(), publishedCourse.getId())
                .orElseGet(() -> enrollmentRepository.save(Enrollment.builder()
                        .student(dropped).course(publishedCourse).status(EnrollmentStatus.DROPPED).build()));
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
    void reviewLifecycleAndModerationWorkEndToEnd() throws Exception {
        // DROPPED student blocked, rating > 5 rejected, draft course hidden
        mockMvc.perform(post("/api/reviews/courses/" + publishedCourse.getId())
                        .header("Authorization", "Bearer " + droppedToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rating\": 5, \"comment\": \"Good\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/reviews/courses/" + publishedCourse.getId())
                        .header("Authorization", "Bearer " + enrolledToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rating\": 6, \"comment\": \"Too high\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/reviews/courses/" + draftCourse.getId()))
                .andExpect(status().isNotFound());

        // Create (201) -> duplicate (409) -> update (200) -> public breakdown -> admin delete (200)
        MvcResult createRes = mockMvc.perform(post("/api/reviews/courses/" + publishedCourse.getId())
                        .header("Authorization", "Bearer " + enrolledToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rating\": 4, \"comment\": \"Very helpful\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.rating").value(4))
                .andReturn();

        long reviewId = objectMapper.readTree(createRes.getResponse().getContentAsString())
                .path("data").path("id").asLong();

        mockMvc.perform(post("/api/reviews/courses/" + publishedCourse.getId())
                        .header("Authorization", "Bearer " + enrolledToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rating\": 5, \"comment\": \"Dup\"}"))
                .andExpect(status().isConflict());

        mockMvc.perform(put("/api/reviews/courses/" + publishedCourse.getId())
                        .header("Authorization", "Bearer " + enrolledToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rating\": 5, \"comment\": \"Updated to 5\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rating").value(5));

        mockMvc.perform(get("/api/reviews/courses/" + publishedCourse.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalReviews").value(1))
                .andExpect(jsonPath("$.data.fiveStars").value(1))
                .andExpect(jsonPath("$.data.averageRating").value(5.0));

        mockMvc.perform(delete("/api/reviews/" + reviewId)
                        .header("Authorization", "Bearer " + enrolledToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete("/api/reviews/" + reviewId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());
    }

    @Test
    @SuppressWarnings("unchecked")
    void searchEndpointsValidateBoundsHandleOutagesAndAllowAdminReindex() throws Exception {
        mockMvc.perform(get("/api/search/courses").param("size", "0"))
                .andExpect(status().isBadRequest());

        when(elasticsearchClient.search(any(Function.class), eq(CourseDocument.class)))
                .thenThrow(new IOException("ES unreachable"));
        mockMvc.perform(get("/api/search/courses").param("query", "spring"))
                .andExpect(status().isBadGateway());

        CourseDocument doc = CourseDocument.builder()
                .id(String.valueOf(publishedCourse.getId()))
                .courseId(publishedCourse.getId())
                .title(publishedCourse.getTitle())
                .status("PUBLISHED")
                .instructorName("Inst Tester")
                .price(BigDecimal.ZERO)
                .averageRating(5.0)
                .totalStudents(1)
                .build();

        Hit<CourseDocument> hit = mock(Hit.class);
        when(hit.id()).thenReturn(doc.getId());
        when(hit.source()).thenReturn(doc);
        when(hit.score()).thenReturn(1.5);

        HitsMetadata<CourseDocument> hitsMeta = mock(HitsMetadata.class);
        when(hitsMeta.hits()).thenReturn(List.of(hit));
        when(hitsMeta.total()).thenReturn(TotalHits.of(t -> t.value(1).relation(TotalHitsRelation.Eq)));

        SearchResponse<CourseDocument> esResponse = mock(SearchResponse.class);
        when(esResponse.hits()).thenReturn(hitsMeta);
        when(elasticsearchClient.search(any(Function.class), eq(CourseDocument.class))).thenReturn(esResponse);

        mockMvc.perform(get("/api/search/courses").param("query", "spring"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content[0].title").value("Spring Search Masterclass"));

        mockMvc.perform(post("/api/search/reindex")
                        .header("Authorization", "Bearer " + enrolledToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/search/reindex")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.indexedCourses").isNumber());
    }
}
