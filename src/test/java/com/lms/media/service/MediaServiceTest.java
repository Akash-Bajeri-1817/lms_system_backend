package com.lms.media.service;

import com.lms.course.entity.Course;
import com.lms.course.entity.CourseStatus;
import com.lms.course.entity.Lesson;
import com.lms.course.entity.LessonType;
import com.lms.course.entity.MediaStatus;
import com.lms.course.entity.Module;
import com.lms.course.repository.CourseRepository;
import com.lms.course.repository.LessonRepository;
import com.lms.course.service.CourseAccessHelper;
import com.lms.enrollment.entity.EnrollmentStatus;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.exception.BusinessValidationException;
import com.lms.exception.ForbiddenOperationException;
import com.lms.progress.entity.Certificate;
import com.lms.progress.repository.CertificateRepository;
import com.lms.user.entity.Role;
import com.lms.user.entity.User;
import com.lms.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MediaServiceTest {

    @Mock private S3Client s3Client;
    @Mock private S3Presigner s3Presigner;
    @Mock private MediaMetadataService mediaMetadataService;
    @Mock private CourseRepository courseRepository;
    @Mock private LessonRepository lessonRepository;
    @Mock private EnrollmentRepository enrollmentRepository;
    @Mock private CertificateRepository certificateRepository;
    @Mock private UserRepository userRepository;
    @Mock private CourseAccessHelper courseAccessHelper;
    @Mock private StreamingTokenService streamingTokenService;

    @InjectMocks
    private MediaService mediaService;

    private User instructor;
    private User student;
    private Course course;
    private Lesson lesson;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(mediaService, "bucketName", "lms-media-bucket");
        ReflectionTestUtils.setField(mediaService, "presignedUrlExpiry", 10);
        ReflectionTestUtils.setField(mediaService, "videoSegmentExpiryMinutes", 120);
        ReflectionTestUtils.setField(mediaService, "appBaseUrl", "http://localhost:8080");

        instructor = User.builder().id(10L).email("inst@lms.local").role(Role.INSTRUCTOR).build();
        student = User.builder().id(20L).email("stud@lms.local").role(Role.STUDENT).build();
        course = Course.builder()
                .id(100L)
                .title("Spring Security")
                .status(CourseStatus.PUBLISHED)
                .instructor(instructor)
                .build();
        Module module = Module.builder().id(50L).course(course).title("Intro").build();
        lesson = Lesson.builder()
                .id(200L)
                .module(module)
                .title("HLS Basics")
                .type(LessonType.VIDEO)
                .mediaStatus(MediaStatus.NONE)
                .free(false)
                .build();
    }

    private static final byte[] PNG_BYTES = new byte[]{
            (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D
    };
    private static final byte[] MP4_BYTES = new byte[]{
            0x00, 0x00, 0x00, 0x18, 'f', 't', 'y', 'p', 'm', 'p', '4', '2'
    };

    @Test
    void uploadThumbnail_updatesCourseAndDeletesOldThumbnail() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "cover.png", "image/png; charset=utf-8", PNG_BYTES);

        when(mediaMetadataService.saveThumbnailKey(eq(100L), anyString()))
                .thenReturn("thumbnails/course-100/old.png");

        String newKey = mediaService.uploadThumbnail(100L, file);

        assertThat(newKey).startsWith("thumbnails/course-100/").endsWith(".png");
        verify(mediaMetadataService).authorizeThumbnailUpload(100L);
        verify(s3Client).putObject(any(PutObjectRequest.class), any(RequestBody.class));
        verify(mediaMetadataService).saveThumbnailKey(100L, newKey);
        verify(s3Client).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void uploadThumbnail_rejectsSpoofedMagicBytesAndDisallowedMimeOrEmptyFile() {
        MockMultipartFile spoofed = new MockMultipartFile(
                "file", "evil.png", "image/png", "not-actually-png".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> mediaService.uploadThumbnail(100L, spoofed))
                .isInstanceOf(BusinessValidationException.class)
                .hasMessageContaining("does not match declared type");
        verifyNoInteractions(s3Client);

        MockMultipartFile badType = new MockMultipartFile(
                "file", "script.sh", "text/plain", "echo hi".getBytes());
        assertThatThrownBy(() -> mediaService.uploadThumbnail(100L, badType))
                .isInstanceOf(BusinessValidationException.class)
                .hasMessageContaining("File type not allowed");

        MockMultipartFile empty = new MockMultipartFile("file", "empty.png", "image/png", new byte[0]);
        assertThatThrownBy(() -> mediaService.uploadThumbnail(100L, empty))
                .isInstanceOf(BusinessValidationException.class)
                .hasMessageContaining("must not be empty");
    }

    @Test
    void uploadVideo_marksProcessingAndPublishesEvent_andCleansUpOnDbError() throws Exception {
        MockMultipartFile video = new MockMultipartFile(
                "file", "lecture.mp4", "video/mp4", MP4_BYTES);

        String key = mediaService.uploadVideo(200L, video);

        assertThat(key).startsWith("videos/raw/lesson-200/").endsWith(".mp4");
        verify(mediaMetadataService).authorizeLessonMediaUpload(200L);
        verify(s3Client).putObject(any(PutObjectRequest.class), any(RequestBody.class));
        verify(mediaMetadataService).markVideoProcessing(200L, key, "lecture.mp4");

        doThrow(new RuntimeException("DB outage"))
                .when(mediaMetadataService).markVideoProcessing(eq(200L), anyString(), eq("lecture.mp4"));
        assertThatThrownBy(() -> mediaService.uploadVideo(200L, video))
                .isInstanceOf(RuntimeException.class);
        verify(s3Client, atLeastOnce()).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void getCourseThumbnailUrl_allowsPublishedCourseWithoutAuthAndSignsWithDefaultExpiry() throws Exception {
        course.setThumbnailUrl("thumbnails/course-100/thumb.png");
        when(courseRepository.findById(100L)).thenReturn(Optional.of(course));
        mockPresignUrl("http://localhost:9000/signed-thumb");

        String url = mediaService.getCourseThumbnailUrl(100L);

        assertThat(url).isEqualTo("http://localhost:9000/signed-thumb");
        verify(s3Presigner).presignGetObject(argThat((GetObjectPresignRequest req) ->
                req != null && Duration.ofMinutes(10).equals(req.signatureDuration())));
    }

    @Test
    void getAuthorizedAccessUrl_enforcesKeyOwnershipAndEnrollment() throws Exception {
        when(courseAccessHelper.getCurrentUser()).thenReturn(student);
        when(lessonRepository.findWithCourseById(200L)).thenReturn(Optional.of(lesson));
        when(courseAccessHelper.canManageCourse(course, student)).thenReturn(false);

        assertThatThrownBy(() -> mediaService.getAuthorizedAccessUrl("videos/hls/lesson-200/master.m3u8"))
                .isInstanceOf(ForbiddenOperationException.class);

        when(enrollmentRepository.existsByStudentIdAndCourseIdAndStatusNot(20L, 100L, EnrollmentStatus.DROPPED))
                .thenReturn(false);
        assertThatThrownBy(() -> mediaService.getAuthorizedAccessUrl("attachments/lesson-200/doc.pdf"))
                .isInstanceOf(ForbiddenOperationException.class);

        Certificate otherCert = Certificate.builder().certificateNumber("LMS-2026-00001").student(instructor).build();
        when(certificateRepository.findByCertificateNumber("LMS-2026-00001")).thenReturn(Optional.of(otherCert));
        assertThatThrownBy(() -> mediaService.getAuthorizedAccessUrl("certificates/LMS-2026-00001.pdf"))
                .isInstanceOf(ForbiddenOperationException.class);

        assertThatThrownBy(() -> mediaService.getAuthorizedAccessUrl("../secret.txt"))
                .isInstanceOf(BusinessValidationException.class);

        when(enrollmentRepository.existsByStudentIdAndCourseIdAndStatusNot(20L, 100L, EnrollmentStatus.DROPPED))
                .thenReturn(true);
        mockPresignUrl("http://localhost:9000/signed-attachment");
        assertThat(mediaService.getAuthorizedAccessUrl("attachments/lesson-200/doc.pdf"))
                .isEqualTo("http://localhost:9000/signed-attachment");
    }

    @Test
    void hlsPlaylists_rewriteVariantsAndPresignSegments() throws Exception {
        lesson.setContentUrl("videos/hls/lesson-200/master.m3u8");
        lesson.setMediaStatus(MediaStatus.READY);

        when(streamingTokenService.validateAndExtractUserId("tok123", 200L)).thenReturn(20L);
        when(courseAccessHelper.getCurrentUserOptional()).thenReturn(Optional.of(student));
        when(lessonRepository.findWithCourseById(200L)).thenReturn(Optional.of(lesson));
        when(courseAccessHelper.canManageCourse(course, student)).thenReturn(false);
        when(enrollmentRepository.existsByStudentIdAndCourseIdAndStatusNot(20L, 100L, EnrollmentStatus.DROPPED))
                .thenReturn(true);

        when(s3Client.getObjectAsBytes(argThat((GetObjectRequest req) ->
                req != null && "videos/hls/lesson-200/master.m3u8".equals(req.key()))))
                .thenReturn(ResponseBytes.fromByteArray(
                        GetObjectResponse.builder().build(),
                        "#EXTM3U\n#EXT-X-VERSION:3\n720p/index.m3u8\n360p/index.m3u8\n".getBytes(StandardCharsets.UTF_8)));

        String master = mediaService.getRewrittenMasterPlaylist(200L, "tok123");
        assertThat(master)
                .contains("http://localhost:8080/api/media/lessons/200/hls/720p/index.m3u8?token=tok123")
                .contains("http://localhost:8080/api/media/lessons/200/hls/360p/index.m3u8?token=tok123");

        when(s3Client.getObjectAsBytes(argThat((GetObjectRequest req) ->
                req != null && "videos/hls/lesson-200/720p/index.m3u8".equals(req.key()))))
                .thenReturn(ResponseBytes.fromByteArray(
                        GetObjectResponse.builder().build(),
                        "#EXTM3U\n#EXTINF:10.0,\nsegment_000.ts\n#EXT-X-ENDLIST\n".getBytes(StandardCharsets.UTF_8)));
        mockPresignUrl("http://localhost:9000/signed/segment_000.ts");

        String variant = mediaService.getRewrittenVariantPlaylist(200L, "720p", "tok123");
        assertThat(variant)
                .contains("http://localhost:9000/signed/segment_000.ts")
                .doesNotContain("\nsegment_000.ts\n");
        verify(s3Presigner).presignGetObject(argThat((GetObjectPresignRequest req) ->
                req != null && Duration.ofMinutes(120).equals(req.signatureDuration())));
    }

    @Test
    void watchLesson_returnsTokenizedMasterPlaylistUrlAndWatermark() {
        lesson.setContentUrl("videos/hls/lesson-200/master.m3u8");
        lesson.setMediaStatus(MediaStatus.READY);

        when(courseAccessHelper.getCurrentUser()).thenReturn(student);
        when(streamingTokenService.isValidFor("tok123", 20L, 200L)).thenReturn(true);
        when(lessonRepository.findWithCourseById(200L)).thenReturn(Optional.of(lesson));
        when(courseAccessHelper.canManageCourse(course, student)).thenReturn(false);
        when(enrollmentRepository.existsByStudentIdAndCourseIdAndStatusNot(20L, 100L, EnrollmentStatus.DROPPED))
                .thenReturn(true);

        Map<String, String> res = mediaService.watchLesson(200L, "tok123");
        assertThat(res.get("videoUrl"))
                .isEqualTo("http://localhost:8080/api/media/lessons/200/hls/master.m3u8?token=tok123");
        assertThat(res.get("watermark")).isNotBlank();
    }

    private void mockPresignUrl(String url) throws Exception {
        PresignedGetObjectRequest presigned = mock(PresignedGetObjectRequest.class);
        when(presigned.url()).thenReturn(URI.create(url).toURL());
        when(s3Presigner.presignGetObject(any(GetObjectPresignRequest.class))).thenReturn(presigned);
    }
}
