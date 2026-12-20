package com.lms.media.controller;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lms.course.entity.Course;
import com.lms.course.entity.CourseStatus;
import com.lms.course.entity.Lesson;
import com.lms.course.entity.LessonType;
import com.lms.course.entity.MediaStatus;
import com.lms.course.entity.Module;
import com.lms.course.repository.CourseRepository;
import com.lms.course.repository.LessonRepository;
import com.lms.course.repository.ModuleRepository;
import com.lms.enrollment.entity.Enrollment;
import com.lms.enrollment.entity.EnrollmentStatus;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.media.producer.VideoEventProducer;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MediaIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private CourseRepository courseRepository;
    @Autowired private ModuleRepository moduleRepository;
    @Autowired private LessonRepository lessonRepository;
    @Autowired private EnrollmentRepository enrollmentRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JwtService jwtService;

    @MockitoBean private S3Client s3Client;
    @MockitoBean private S3Presigner s3Presigner;
    @MockitoBean private VideoEventProducer videoEventProducer;
    @MockitoBean private RazorpayGateway razorpayGateway;
    @MockitoBean private CourseSearchRepository courseSearchRepository;
    @MockitoBean private ElasticsearchClient elasticsearchClient;

    private User owner;
    private User otherInstructor;
    private User enrolledStudent;
    private User droppedStudent;
    private User unenrolledStudent;

    private String ownerToken;
    private String otherInstructorToken;
    private String enrolledToken;
    private String droppedToken;
    private String unenrolledToken;

    private Course course;
    private Lesson paidVideoLesson;
    private Lesson freePreviewLesson;

    @BeforeEach
    void setUp() throws Exception {
        owner = getOrCreate("media-owner@lms.com", Role.INSTRUCTOR, "Owner");
        otherInstructor = getOrCreate("media-other-inst@lms.com", Role.INSTRUCTOR, "Other");
        enrolledStudent = getOrCreate("media-enrolled@lms.com", Role.STUDENT, "Enrolled");
        droppedStudent = getOrCreate("media-dropped@lms.com", Role.STUDENT, "Dropped");
        unenrolledStudent = getOrCreate("media-outsider@lms.com", Role.STUDENT, "Outsider");

        ownerToken = jwtService.generateToken(owner);
        otherInstructorToken = jwtService.generateToken(otherInstructor);
        enrolledToken = jwtService.generateToken(enrolledStudent);
        droppedToken = jwtService.generateToken(droppedStudent);
        unenrolledToken = jwtService.generateToken(unenrolledStudent);

        course = courseRepository.findBySlug("media-hls-course").orElseGet(() ->
                courseRepository.save(Course.builder()
                        .title("Media HLS Course")
                        .slug("media-hls-course")
                        .status(CourseStatus.PUBLISHED)
                        .price(BigDecimal.valueOf(499))
                        .instructor(owner)
                        .build()));

        Module module = moduleRepository.findByCourseIdOrderByPositionAsc(course.getId()).stream()
                .findFirst()
                .orElseGet(() -> moduleRepository.save(Module.builder()
                        .course(course)
                        .title("Video Module")
                        .position(1)
                        .build()));

        var existingLessons = lessonRepository.findByModuleIdOrderByPositionAsc(module.getId());
        if (existingLessons.isEmpty()) {
            paidVideoLesson = lessonRepository.save(Lesson.builder()
                    .module(module)
                    .title("Paid HLS Lesson")
                    .type(LessonType.VIDEO)
                    .contentUrl("videos/hls/lesson-paid/master.m3u8")
                    .mediaStatus(MediaStatus.READY)
                    .position(1)
                    .free(false)
                    .build());
            freePreviewLesson = lessonRepository.save(Lesson.builder()
                    .module(module)
                    .title("Free Preview Lesson")
                    .type(LessonType.VIDEO)
                    .contentUrl("videos/hls/lesson-free/master.m3u8")
                    .mediaStatus(MediaStatus.READY)
                    .position(2)
                    .free(true)
                    .build());
        } else {
            paidVideoLesson = existingLessons.get(0);
            freePreviewLesson = existingLessons.get(1);
            paidVideoLesson.setContentUrl("videos/hls/lesson-" + paidVideoLesson.getId() + "/master.m3u8");
            paidVideoLesson.setMediaStatus(MediaStatus.READY);
            paidVideoLesson = lessonRepository.save(paidVideoLesson);

            freePreviewLesson.setContentUrl("videos/hls/lesson-" + freePreviewLesson.getId() + "/master.m3u8");
            freePreviewLesson.setMediaStatus(MediaStatus.READY);
            freePreviewLesson = lessonRepository.save(freePreviewLesson);
        }

        if (!existingLessons.isEmpty() || paidVideoLesson.getContentUrl().contains("lesson-paid")) {
            paidVideoLesson.setContentUrl("videos/hls/lesson-" + paidVideoLesson.getId() + "/master.m3u8");
            paidVideoLesson = lessonRepository.save(paidVideoLesson);
            freePreviewLesson.setContentUrl("videos/hls/lesson-" + freePreviewLesson.getId() + "/master.m3u8");
            freePreviewLesson = lessonRepository.save(freePreviewLesson);
        }

        enrollmentRepository.findByStudentIdAndCourseId(enrolledStudent.getId(), course.getId())
                .orElseGet(() -> enrollmentRepository.save(Enrollment.builder()
                        .student(enrolledStudent)
                        .course(course)
                        .status(EnrollmentStatus.ACTIVE)
                        .build()));

        enrollmentRepository.findByStudentIdAndCourseId(droppedStudent.getId(), course.getId())
                .orElseGet(() -> enrollmentRepository.save(Enrollment.builder()
                        .student(droppedStudent)
                        .course(course)
                        .status(EnrollmentStatus.DROPPED)
                        .build()));

        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().build());

        PresignedGetObjectRequest presigned = mock(PresignedGetObjectRequest.class);
        when(presigned.url()).thenReturn(URI.create("http://localhost:9000/signed-object").toURL());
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
    void uploadsEnforceOwnershipAndPersistKeysAndStatus() throws Exception {
        byte[] pngHeader = new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00};
        byte[] mp4Header = new byte[]{0x00, 0x00, 0x00, 0x18, 'f', 't', 'y', 'p', 'm', 'p', '4', '2'};

        MockMultipartFile image = new MockMultipartFile("file", "thumb.png", "image/png", pngHeader);

        mockMvc.perform(multipart("/api/media/courses/" + course.getId() + "/thumbnail")
                        .file(image)
                        .header("Authorization", "Bearer " + otherInstructorToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(multipart("/api/media/courses/" + course.getId() + "/thumbnail")
                        .file(image)
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fileKey").value(containsString("thumbnails/course-" + course.getId())));

        // Public visitors can fetch thumbnail presigned URL for PUBLISHED course without login
        mockMvc.perform(get("/api/media/courses/" + course.getId() + "/thumbnail"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.url").value("http://localhost:9000/signed-object"));

        Course updated = courseRepository.findById(course.getId()).orElseThrow();
        assertThat(updated.getThumbnailUrl()).startsWith("thumbnails/course-" + course.getId());

        MockMultipartFile badFile = new MockMultipartFile("file", "bad.txt", "text/plain", "text".getBytes());
        mockMvc.perform(multipart("/api/media/lessons/" + paidVideoLesson.getId() + "/video")
                        .file(badFile)
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isBadRequest());

        MockMultipartFile spoofedVideo = new MockMultipartFile("file", "fake.mp4", "video/mp4", "not-an-mp4".getBytes());
        mockMvc.perform(multipart("/api/media/lessons/" + paidVideoLesson.getId() + "/video")
                        .file(spoofedVideo)
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isBadRequest());

        MockMultipartFile video = new MockMultipartFile("file", "clip.mp4", "video/mp4", mp4Header);
        mockMvc.perform(multipart("/api/media/lessons/" + paidVideoLesson.getId() + "/video")
                        .file(video)
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mediaStatus").value("PROCESSING"));

        verify(videoEventProducer).publishVideoUploaded(any(), any(), any());
    }

    @Test
    void streamingEndpointsAndHlsRewriterEnforceActiveEnrollmentAndToken() throws Exception {
        // Unenrolled and DROPPED students are blocked from paid lesson stream, stream-token, and /access video key
        mockMvc.perform(get("/api/media/lessons/" + paidVideoLesson.getId() + "/stream")
                        .header("Authorization", "Bearer " + unenrolledToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/media/lessons/" + paidVideoLesson.getId() + "/stream-token")
                        .header("Authorization", "Bearer " + droppedToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/media/access")
                        .param("fileKey", "videos/hls/lesson-" + paidVideoLesson.getId() + "/master.m3u8")
                        .header("Authorization", "Bearer " + enrolledToken))
                .andExpect(status().isForbidden());

        // Free preview lesson IS accessible even to unenrolled authenticated student
        mockMvc.perform(get("/api/media/lessons/" + freePreviewLesson.getId() + "/stream-token")
                        .header("Authorization", "Bearer " + unenrolledToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.streamingToken").isNotEmpty());

        // Actively enrolled student obtains streamingToken -> /watch -> tokenized /hls playlists
        MvcResult tokenRes = mockMvc.perform(get("/api/media/lessons/" + paidVideoLesson.getId() + "/stream-token")
                        .header("Authorization", "Bearer " + enrolledToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode tokenJson = objectMapper.readTree(tokenRes.getResponse().getContentAsString());
        String streamingToken = tokenJson.path("data").path("streamingToken").asText();

        mockMvc.perform(get("/api/media/lessons/" + paidVideoLesson.getId() + "/watch")
                        .param("token", streamingToken)
                        .header("Authorization", "Bearer " + enrolledToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.videoUrl").value(containsString("/api/media/lessons/" + paidVideoLesson.getId() + "/hls/master.m3u8")))
                .andExpect(jsonPath("$.data.watermark").isNotEmpty());

        when(s3Client.getObjectAsBytes(argThat((GetObjectRequest req) ->
                req != null && req.key().endsWith("master.m3u8"))))
                .thenReturn(ResponseBytes.fromByteArray(
                        GetObjectResponse.builder().build(),
                        "#EXTM3U\n#EXT-X-VERSION:3\n720p/index.m3u8\n".getBytes(StandardCharsets.UTF_8)));

        when(s3Client.getObjectAsBytes(argThat((GetObjectRequest req) ->
                req != null && req.key().endsWith("720p/index.m3u8"))))
                .thenReturn(ResponseBytes.fromByteArray(
                        GetObjectResponse.builder().build(),
                        "#EXTM3U\n#EXTINF:10.0,\nsegment_000.ts\n#EXT-X-ENDLIST\n".getBytes(StandardCharsets.UTF_8)));

        // HLS player requests master.m3u8 and variant playlist using signed streamingToken without Bearer header
        mockMvc.perform(get("/api/media/lessons/" + paidVideoLesson.getId() + "/hls/master.m3u8")
                        .param("token", streamingToken))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/hls/720p/index.m3u8?token=")));

        mockMvc.perform(get("/api/media/lessons/" + paidVideoLesson.getId() + "/hls/720p/index.m3u8")
                        .param("token", streamingToken))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("http://localhost:9000/signed-object")));

        // Invalid token is rejected with 401
        mockMvc.perform(get("/api/media/lessons/" + paidVideoLesson.getId() + "/hls/master.m3u8")
                        .param("token", "invalid-token"))
                .andExpect(status().isUnauthorized());
    }
}
