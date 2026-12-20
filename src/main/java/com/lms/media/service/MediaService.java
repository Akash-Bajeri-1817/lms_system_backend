package com.lms.media.service;

import com.lms.course.entity.Course;
import com.lms.course.entity.CourseStatus;
import com.lms.course.entity.Lesson;
import com.lms.course.entity.MediaStatus;
import com.lms.course.repository.CourseRepository;
import com.lms.course.repository.LessonRepository;
import com.lms.course.service.CourseAccessHelper;
import com.lms.enrollment.entity.EnrollmentStatus;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.exception.BusinessValidationException;
import com.lms.exception.ExternalServiceException;
import com.lms.exception.ForbiddenOperationException;
import com.lms.exception.ResourceNotFoundException;
import com.lms.exception.UnauthorizedException;
import com.lms.progress.entity.Certificate;
import com.lms.progress.repository.CertificateRepository;
import com.lms.user.entity.Role;
import com.lms.user.entity.User;
import com.lms.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Manages S3 media uploads, ownership/enrollment access checks, streaming tokens, and HLS playlist rewriting.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MediaService {

    private static final long MAX_IMAGE_SIZE = 5L * 1024 * 1024;
    private static final long MAX_VIDEO_SIZE = 500L * 1024 * 1024;
    private static final long MAX_DOC_SIZE = 50L * 1024 * 1024;

    private static final Set<String> ALLOWED_IMAGE_TYPES = Set.of(
            "image/jpeg", "image/png", "image/webp"
    );
    private static final Set<String> ALLOWED_VIDEO_TYPES = Set.of(
            "video/mp4", "video/mpeg", "video/quicktime"
    );
    private static final Set<String> ALLOWED_DOCUMENT_TYPES = Set.of(
            "application/pdf",
            "application/vnd.ms-powerpoint",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    );
    private static final Map<String, String> EXTENSION_BY_MIME = Map.ofEntries(
            Map.entry("image/jpeg", ".jpg"),
            Map.entry("image/png", ".png"),
            Map.entry("image/webp", ".webp"),
            Map.entry("video/mp4", ".mp4"),
            Map.entry("video/mpeg", ".mpeg"),
            Map.entry("video/quicktime", ".mov"),
            Map.entry("application/pdf", ".pdf"),
            Map.entry("application/vnd.ms-powerpoint", ".ppt"),
            Map.entry("application/vnd.openxmlformats-officedocument.presentationml.presentation", ".pptx")
    );
    private static final Set<String> ALLOWED_HLS_VARIANTS = Set.of("720p", "480p", "360p");

    private static final Pattern THUMBNAIL_KEY_PATTERN = Pattern.compile("^thumbnails/course-(\\d+)/[^/]+$");
    private static final Pattern ATTACHMENT_KEY_PATTERN = Pattern.compile("^attachments/lesson-(\\d+)/[^/]+$");
    private static final Pattern VIDEO_KEY_PATTERN = Pattern.compile("^videos/(?:raw|hls)/lesson-(\\d+)/.+$");
    private static final Pattern CERTIFICATE_KEY_PATTERN = Pattern.compile("^certificates/([^/]+)\\.pdf$");
    private static final Pattern VARIANT_LINE_PATTERN = Pattern.compile("(?:^|/)((?:720p|480p|360p))/index\\.m3u8$");

    private final S3Client s3Client;
    private final S3Presigner s3Presigner;
    private final MediaMetadataService mediaMetadataService;
    private final CourseRepository courseRepository;
    private final LessonRepository lessonRepository;
    private final EnrollmentRepository enrollmentRepository;
    private final CertificateRepository certificateRepository;
    private final UserRepository userRepository;
    private final CourseAccessHelper courseAccessHelper;
    private final StreamingTokenService streamingTokenService;

    @Value("${aws.s3.bucket-name}")
    private String bucketName;

    @Value("${aws.s3.presigned-url-expiry:10}")
    private int presignedUrlExpiry = 10;

    @Value("${aws.s3.video-segment-expiry-minutes:120}")
    private int videoSegmentExpiryMinutes = 120;

    @Value("${application.base-url:http://localhost:8080}")
    private String appBaseUrl = "http://localhost:8080";

    public int getPresignedUrlExpiryMinutes() {
        return presignedUrlExpiry;
    }

    public String uploadThumbnail(Long courseId, MultipartFile file) throws IOException {
        String contentType = validateFile(file, ALLOWED_IMAGE_TYPES, MAX_IMAGE_SIZE);
        mediaMetadataService.authorizeThumbnailUpload(courseId);

        String key = "thumbnails/course-" + courseId + "/" + UUID.randomUUID() + EXTENSION_BY_MIME.get(contentType);
        uploadToS3(key, file, contentType);

        String previousKey;
        try {
            previousKey = mediaMetadataService.saveThumbnailKey(courseId, key);
        } catch (RuntimeException ex) {
            deleteFileSafely(key);
            throw ex;
        }

        if (previousKey != null && !previousKey.isBlank() && !previousKey.equals(key)) {
            deleteFileSafely(previousKey);
        }
        return key;
    }

    public String uploadVideo(Long lessonId, MultipartFile file) throws IOException {
        String contentType = validateFile(file, ALLOWED_VIDEO_TYPES, MAX_VIDEO_SIZE);
        mediaMetadataService.authorizeLessonMediaUpload(lessonId);

        String key = "videos/raw/lesson-" + lessonId + "/" + UUID.randomUUID() + EXTENSION_BY_MIME.get(contentType);
        uploadToS3(key, file, contentType);

        String originalFilename = file.getOriginalFilename() != null ? file.getOriginalFilename() : "video.mp4";
        try {
            mediaMetadataService.markVideoProcessing(lessonId, key, originalFilename);
        } catch (RuntimeException ex) {
            deleteFileSafely(key);
            throw ex;
        }
        return key;
    }

    public String uploadAttachment(Long lessonId, MultipartFile file) throws IOException {
        String contentType = validateFile(file, ALLOWED_DOCUMENT_TYPES, MAX_DOC_SIZE);
        mediaMetadataService.authorizeLessonMediaUpload(lessonId);

        String key = "attachments/lesson-" + lessonId + "/" + UUID.randomUUID() + EXTENSION_BY_MIME.get(contentType);
        uploadToS3(key, file, contentType);

        String previousKey;
        try {
            previousKey = mediaMetadataService.saveAttachmentKey(lessonId, key);
        } catch (RuntimeException ex) {
            deleteFileSafely(key);
            throw ex;
        }

        if (previousKey != null && previousKey.startsWith("attachments/") && !previousKey.equals(key)) {
            deleteFileSafely(previousKey);
        }
        return key;
    }

    public String uploadCertificate(String certificateNumber, byte[] pdfBytes) {
        String key = "certificates/" + certificateNumber + ".pdf";
        try {
            s3Client.putObject(
                    PutObjectRequest.builder()
                            .bucket(bucketName)
                            .key(key)
                            .contentType("application/pdf")
                            .build(),
                    RequestBody.fromBytes(pdfBytes)
            );
            log.info("Certificate uploaded: {}", key);
            return key;
        } catch (SdkException ex) {
            throw new ExternalServiceException("Failed to upload certificate PDF to storage", ex);
        }
    }

    @Transactional(readOnly = true)
    public String getCourseThumbnailUrl(Long courseId) {
        Course course = courseRepository.findById(courseId)
                .orElseThrow(() -> new ResourceNotFoundException("Course not found"));
        if (course.getStatus() != CourseStatus.PUBLISHED) {
            User currentUser = courseAccessHelper.getCurrentUserOptional()
                    .orElseThrow(() -> new ResourceNotFoundException("Course not found"));
            courseAccessHelper.assertCanManageCourse(course, currentUser);
        }
        String thumbnailKey = course.getThumbnailUrl();
        if (thumbnailKey == null || thumbnailKey.isBlank()) {
            throw new ResourceNotFoundException("Thumbnail not found");
        }
        if (thumbnailKey.startsWith("http://") || thumbnailKey.startsWith("https://")) {
            return thumbnailKey;
        }
        return generatePresignedUrl(normalizeAndValidateFileKey(thumbnailKey));
    }

    @Transactional(readOnly = true)
    public String getAuthorizedAccessUrl(String rawFileKey) {
        String fileKey = normalizeAndValidateFileKey(rawFileKey);
        User currentUser = courseAccessHelper.getCurrentUser();

        Matcher thumbMatcher = THUMBNAIL_KEY_PATTERN.matcher(fileKey);
        if (thumbMatcher.matches()) {
            Long courseId = Long.parseLong(thumbMatcher.group(1));
            Course course = courseRepository.findById(courseId)
                    .orElseThrow(() -> new ResourceNotFoundException("Course not found"));
            if (course.getStatus() != CourseStatus.PUBLISHED) {
                courseAccessHelper.assertCanManageCourse(course, currentUser);
            }
            return generatePresignedUrl(fileKey);
        }

        Matcher attachMatcher = ATTACHMENT_KEY_PATTERN.matcher(fileKey);
        if (attachMatcher.matches()) {
            Long lessonId = Long.parseLong(attachMatcher.group(1));
            Lesson lesson = findLessonWithCourse(lessonId);
            assertCanAccessLessonContent(lesson, currentUser);
            return generatePresignedUrl(fileKey);
        }

        Matcher videoMatcher = VIDEO_KEY_PATTERN.matcher(fileKey);
        if (videoMatcher.matches()) {
            Long lessonId = Long.parseLong(videoMatcher.group(1));
            Lesson lesson = findLessonWithCourse(lessonId);
            if (!courseAccessHelper.canManageCourse(lesson.getModule().getCourse(), currentUser)) {
                throw new ForbiddenOperationException(
                        "Students must use /api/media/lessons/{lessonId}/stream-token and /watch to stream videos"
                );
            }
            return generatePresignedUrl(fileKey);
        }

        Matcher certMatcher = CERTIFICATE_KEY_PATTERN.matcher(fileKey);
        if (certMatcher.matches()) {
            String certNumber = certMatcher.group(1);
            Certificate cert = certificateRepository.findByCertificateNumber(certNumber)
                    .orElseThrow(() -> new ResourceNotFoundException("Certificate not found"));
            if (currentUser.getRole() != Role.ADMIN
                    && !cert.getStudent().getId().equals(currentUser.getId())) {
                throw new ForbiddenOperationException("You do not have permission to access this certificate");
            }
            return generatePresignedUrl(fileKey);
        }

        throw new ForbiddenOperationException("You do not have permission to access this file key");
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getLessonMediaStatus(Long lessonId) {
        User currentUser = courseAccessHelper.getCurrentUser();
        Lesson lesson = findLessonWithCourse(lessonId);
        assertCanAccessLessonContent(lesson, currentUser);

        Map<String, Object> status = new LinkedHashMap<>();
        status.put("lessonId", lessonId);
        status.put("type", lesson.getType());
        status.put("mediaStatus", lesson.getMediaStatus());
        status.put("hasContent", lesson.getContentUrl() != null && !lesson.getContentUrl().isBlank());
        return status;
    }

    @Transactional(readOnly = true)
    public Map<String, String> generateStreamInfo(Long lessonId) {
        User currentUser = courseAccessHelper.getCurrentUser();
        Lesson lesson = findLessonWithCourse(lessonId);
        assertCanAccessLessonContent(lesson, currentUser);
        assertHlsReady(lesson);

        String streamingToken = streamingTokenService.generateStreamingToken(currentUser.getId(), lessonId);
        String streamUrl = buildMasterPlaylistUrl(lessonId, streamingToken);

        return Map.of(
                "streamUrl", streamUrl,
                "streamingToken", streamingToken,
                "format", "HLS",
                "expiresInMinutes", String.valueOf(streamingTokenService.getTokenExpiryMinutes()),
                "note", "Use an HLS-compatible player such as hls.js or Video.js"
        );
    }

    @Transactional(readOnly = true)
    public Map<String, String> issueStreamingToken(Long lessonId) {
        User currentUser = courseAccessHelper.getCurrentUser();
        Lesson lesson = findLessonWithCourse(lessonId);
        assertCanAccessLessonContent(lesson, currentUser);

        String streamingToken = streamingTokenService.generateStreamingToken(currentUser.getId(), lessonId);
        return Map.of(
                "streamingToken", streamingToken,
                "expiresInMinutes", String.valueOf(streamingTokenService.getTokenExpiryMinutes()),
                "lessonId", String.valueOf(lessonId)
        );
    }

    @Transactional(readOnly = true)
    public Map<String, String> watchLesson(Long lessonId, String token) {
        User currentUser = courseAccessHelper.getCurrentUser();
        if (!streamingTokenService.isValidFor(token, currentUser.getId(), lessonId)) {
            throw new UnauthorizedException("Invalid or expired streaming token");
        }

        Lesson lesson = findLessonWithCourse(lessonId);
        assertCanAccessLessonContent(lesson, currentUser);
        assertHlsReady(lesson);

        String watermark = Base64.getEncoder().encodeToString(
                ("user:" + currentUser.getId()
                        + ":lesson:" + lessonId
                        + ":time:" + System.currentTimeMillis())
                        .getBytes(StandardCharsets.UTF_8)
        );

        return Map.of(
                "videoUrl", buildMasterPlaylistUrl(lessonId, token),
                "watermark", watermark,
                "format", "HLS",
                "expiresInMinutes", String.valueOf(streamingTokenService.getTokenExpiryMinutes())
        );
    }

    @Transactional(readOnly = true)
    public String getRewrittenMasterPlaylist(Long lessonId, String token) {
        Lesson lesson = validatePlaylistRequest(lessonId, token);
        String rawMaster = readTextObject(lesson.getContentUrl());

        String encodedToken = URLEncoder.encode(token.trim(), StandardCharsets.UTF_8);
        StringBuilder rewritten = new StringBuilder();
        for (String line : rawMaster.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                Matcher matcher = VARIANT_LINE_PATTERN.matcher(trimmed);
                if (matcher.find()) {
                    String variant = matcher.group(1);
                    rewritten.append(normalizeBaseUrl())
                            .append("/api/media/lessons/")
                            .append(lessonId)
                            .append("/hls/")
                            .append(variant)
                            .append("/index.m3u8?token=")
                            .append(encodedToken)
                            .append("\n");
                    continue;
                }
            }
            rewritten.append(line).append("\n");
        }
        return rewritten.toString();
    }

    @Transactional(readOnly = true)
    public String getRewrittenVariantPlaylist(Long lessonId, String variant, String token) {
        if (!ALLOWED_HLS_VARIANTS.contains(variant)) {
            throw new BusinessValidationException("Unsupported HLS variant: " + variant);
        }
        validatePlaylistRequest(lessonId, token);

        String playlistKey = "videos/hls/lesson-" + lessonId + "/" + variant + "/index.m3u8";
        String rawPlaylist = readTextObject(playlistKey);

        StringBuilder rewritten = new StringBuilder();
        for (String line : rawPlaylist.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                if (trimmed.contains("..") || trimmed.contains("/") || trimmed.contains("\\")) {
                    throw new BusinessValidationException("Invalid segment reference in HLS playlist");
                }
                String segmentKey = "videos/hls/lesson-" + lessonId + "/" + variant + "/" + trimmed;
                rewritten.append(generatePresignedUrl(segmentKey, Duration.ofMinutes(videoSegmentExpiryMinutes)))
                        .append("\n");
            } else {
                rewritten.append(line).append("\n");
            }
        }
        return rewritten.toString();
    }

    public String generatePresignedUrl(String fileKey) {
        return generatePresignedUrl(fileKey, Duration.ofMinutes(presignedUrlExpiry));
    }

    public String generatePresignedUrl(String fileKey, Duration duration) {
        try {
            GetObjectPresignRequest presignRequest = GetObjectPresignRequest.builder()
                    .signatureDuration(duration)
                    .getObjectRequest(GetObjectRequest.builder()
                            .bucket(bucketName)
                            .key(fileKey)
                            .build())
                    .build();

            String url = s3Presigner.presignGetObject(presignRequest).url().toString();
            log.debug("Generated presigned URL for {} (ttl={})", fileKey, duration);
            return url;
        } catch (SdkException ex) {
            throw new ExternalServiceException("Failed to generate media access URL", ex);
        }
    }

    public void deleteFile(String fileKey) {
        try {
            s3Client.deleteObject(DeleteObjectRequest.builder()
                    .bucket(bucketName)
                    .key(fileKey)
                    .build());
            log.info("Deleted file from S3: {}", fileKey);
        } catch (SdkException ex) {
            throw new ExternalServiceException("Failed to delete file from storage", ex);
        }
    }

    private Lesson validatePlaylistRequest(Long lessonId, String token) {
        Long tokenUserId = streamingTokenService.validateAndExtractUserId(token, lessonId);

        Optional<User> authenticatedUser = courseAccessHelper.getCurrentUserOptional();
        if (authenticatedUser.isPresent() && !Objects.equals(authenticatedUser.get().getId(), tokenUserId)) {
            throw new ForbiddenOperationException("Streaming token does not belong to the authenticated user");
        }

        User user = authenticatedUser.orElseGet(() -> userRepository.findById(tokenUserId)
                .orElseThrow(() -> new UnauthorizedException("Invalid streaming token user")));

        Lesson lesson = findLessonWithCourse(lessonId);
        assertCanAccessLessonContent(lesson, user);
        assertHlsReady(lesson);
        return lesson;
    }

    private Lesson findLessonWithCourse(Long lessonId) {
        return lessonRepository.findWithCourseById(lessonId)
                .orElseThrow(() -> new ResourceNotFoundException("Lesson not found"));
    }

    private void assertCanAccessLessonContent(Lesson lesson, User user) {
        Course course = lesson.getModule().getCourse();
        if (courseAccessHelper.canManageCourse(course, user)) {
            return;
        }
        if (course.getStatus() != CourseStatus.PUBLISHED) {
            throw new ResourceNotFoundException("Lesson not found");
        }
        if (lesson.isFree()) {
            return;
        }
        boolean enrolled = enrollmentRepository.existsByStudentIdAndCourseIdAndStatusNot(
                user.getId(), course.getId(), EnrollmentStatus.DROPPED);
        if (!enrolled) {
            throw new ForbiddenOperationException("You must have an active enrollment to access this lesson");
        }
    }

    private void assertHlsReady(Lesson lesson) {
        if (lesson.getMediaStatus() == MediaStatus.FAILED) {
            throw new BusinessValidationException("Video transcoding failed — please re-upload the video");
        }
        if (lesson.getContentUrl() == null || !lesson.getContentUrl().endsWith(".m3u8")) {
            throw new BusinessValidationException("Video not yet available — transcoding may still be in progress");
        }
    }

    private String readTextObject(String key) {
        try {
            return s3Client.getObjectAsBytes(GetObjectRequest.builder()
                            .bucket(bucketName)
                            .key(key)
                            .build())
                    .asUtf8String();
        } catch (NoSuchKeyException ex) {
            throw new ResourceNotFoundException("Media playlist not found in storage");
        } catch (SdkException ex) {
            throw new ExternalServiceException("Failed to fetch media playlist from storage", ex);
        }
    }

    private void uploadToS3(String key, MultipartFile file, String contentType) throws IOException {
        try (InputStream inputStream = file.getInputStream()) {
            s3Client.putObject(
                    PutObjectRequest.builder()
                            .bucket(bucketName)
                            .key(key)
                            .contentType(contentType)
                            .contentLength(file.getSize())
                            .build(),
                    RequestBody.fromInputStream(inputStream, file.getSize())
            );
            log.info("Uploaded file to S3: {}", key);
        } catch (SdkException ex) {
            throw new ExternalServiceException("Failed to upload file to storage", ex);
        }
    }

    private String validateFile(MultipartFile file, Set<String> allowedTypes, long maxSize) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new BusinessValidationException("File must not be empty");
        }
        String normalizedType = normalizeContentType(file.getContentType());
        if (normalizedType == null || !allowedTypes.contains(normalizedType)) {
            throw new BusinessValidationException("File type not allowed: " + file.getContentType());
        }
        if (file.getSize() > maxSize) {
            throw new BusinessValidationException(
                    "File too large. Maximum allowed size: " + (maxSize / (1024 * 1024)) + "MB"
            );
        }
        FileSignatureValidator.validateMagicBytes(file, normalizedType);
        return normalizedType;
    }

    private String normalizeContentType(String rawContentType) {
        if (rawContentType == null) {
            return null;
        }
        int semicolonIndex = rawContentType.indexOf(';');
        String baseType = semicolonIndex >= 0 ? rawContentType.substring(0, semicolonIndex) : rawContentType;
        return baseType.trim().toLowerCase(Locale.ROOT);
    }

    private String normalizeAndValidateFileKey(String rawFileKey) {
        if (rawFileKey == null || rawFileKey.isBlank()) {
            throw new BusinessValidationException("fileKey is required");
        }
        String trimmed = rawFileKey.trim();
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.isEmpty() || trimmed.contains("..") || trimmed.contains("\\")) {
            throw new BusinessValidationException("Invalid fileKey format");
        }
        return trimmed;
    }

    private String buildMasterPlaylistUrl(Long lessonId, String streamingToken) {
        return normalizeBaseUrl()
                + "/api/media/lessons/" + lessonId
                + "/hls/master.m3u8?token="
                + URLEncoder.encode(streamingToken, StandardCharsets.UTF_8);
    }

    private String normalizeBaseUrl() {
        return appBaseUrl.endsWith("/") ? appBaseUrl.substring(0, appBaseUrl.length() - 1) : appBaseUrl;
    }

    private void deleteFileSafely(String key) {
        try {
            deleteFile(key);
        } catch (Exception ex) {
            log.warn("Best-effort deletion failed for stale S3 object {}: {}", key, ex.getMessage());
        }
    }
}
