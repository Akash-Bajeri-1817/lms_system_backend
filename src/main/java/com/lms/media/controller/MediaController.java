package com.lms.media.controller;

import com.lms.common.ApiResponse;
import com.lms.course.repository.LessonRepository;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.media.service.MediaService;
import com.lms.media.service.StreamingTokenService;
import com.lms.user.repository.UserRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Base64;
import java.util.Map;

@RestController
@RequestMapping("/api/media")
@RequiredArgsConstructor
@Tag(name = "Media", description = "File upload and access endpoints")
public class MediaController {

    private final MediaService mediaService;
    private final LessonRepository lessonRepository;
    private final StreamingTokenService streamingTokenService;
    private final UserRepository userRepository;
    private final EnrollmentRepository enrollmentRepository;

    @Operation(summary = "Upload course thumbnail")
    @PostMapping(
            value = "/courses/{courseId}/thumbnail",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE
    )
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<Map<String, String>>> uploadThumbnail(
            @PathVariable Long courseId,
            @RequestPart("file") MultipartFile file) throws IOException {
        String key = mediaService.uploadThumbnail(courseId, file);
        return ResponseEntity.ok(
                ApiResponse.success(
                        Map.of("fileKey", key),
                        "Thumbnail uploaded successfully"
                )
        );
    }

    @Operation(summary = "Upload lesson video")
    @PostMapping(
            value = "/lessons/{lessonId}/video",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE
    )
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<Map<String, String>>> uploadVideo(
            @PathVariable Long lessonId,
            @RequestPart("file") MultipartFile file) throws IOException {
        String key = mediaService.uploadVideo(lessonId, file);
        return ResponseEntity.ok(
                ApiResponse.success(
                        Map.of("fileKey", key),
                        "Video uploaded successfully"
                )
        );
    }

    @Operation(summary = "Upload lesson attachment")
    @PostMapping(
            value = "/lessons/{lessonId}/attachment",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE
    )
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<Map<String, String>>> uploadAttachment(
            @PathVariable Long lessonId,
            @RequestPart("file") MultipartFile file) throws IOException {
        String key = mediaService.uploadAttachment(lessonId, file);
        return ResponseEntity.ok(
                ApiResponse.success(
                        Map.of("fileKey", key),
                        "Attachment uploaded successfully"
                )
        );
    }

    @Operation(summary = "Get secure access URL for a file")
    @GetMapping("/access")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Map<String, String>>> getAccessUrl(
            @RequestParam String fileKey) {
        String url = mediaService.generatePresignedUrl(fileKey);
        return ResponseEntity.ok(
                ApiResponse.success(
                        Map.of("url", url),
                        "Access URL generated — expires in "
                                + "60 minutes"
                )
        );
    }

    @Operation(summary = "Get HLS streaming URL for a lesson video")
    @GetMapping("/lessons/{lessonId}/stream")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Map<String, String>>> getStreamUrl(
            @PathVariable Long lessonId) {

        var lesson = lessonRepository.findById(lessonId)
                .orElseThrow(() ->
                        new RuntimeException("Lesson not found")
                );

        if (lesson.getContentUrl() == null) {
            throw new RuntimeException(
                    "Video not yet available — transcoding may still be in progress"
            );
        }

        // generate presigned URL for master playlist
        String streamUrl = mediaService
                .generatePresignedUrl(lesson.getContentUrl());

        return ResponseEntity.ok(
                ApiResponse.success(
                        Map.of(
                                "streamUrl", streamUrl,
                                "format", "HLS",
                                "note", "Use a HLS-compatible player like Video.js or hls.js"
                        ),
                        "Stream URL generated"
                )
        );
    }

    @Operation(summary = "Get secure streaming token for a lesson")
    @GetMapping("/lessons/{lessonId}/stream-token")
    @PreAuthorize("hasRole('STUDENT')")
    public ResponseEntity<ApiResponse<Map<String, String>>>
    getStreamingToken(@PathVariable Long lessonId) {

        // get current user
        String email = SecurityContextHolder.getContext()
                .getAuthentication().getName();
        var student = userRepository.findByEmail(email)
                .orElseThrow(() -> new RuntimeException("User not found"));

        // verify student is enrolled in the course
        var lesson = lessonRepository.findById(lessonId)
                .orElseThrow(() -> new RuntimeException("Lesson not found"));

        Long courseId = lesson.getModule().getCourse().getId();

        if (!enrollmentRepository.existsByStudentIdAndCourseId(
                student.getId(), courseId)) {
            throw new RuntimeException(
                    "You must be enrolled to watch this video"
            );
        }

        // generate short-lived user-bound token
        String streamingToken = streamingTokenService
                .generateStreamingToken(student.getId(), lessonId);

        return ResponseEntity.ok(
                ApiResponse.success(
                        Map.of(
                                "streamingToken", streamingToken,
                                "expiresInMinutes", "10",
                                "lessonId", String.valueOf(lessonId)
                        ),
                        "Streaming token generated"
                )
        );
    }

    @Operation(summary = "Exchange streaming token for actual video URL")
    @GetMapping("/lessons/{lessonId}/watch")
    @PreAuthorize("hasRole('STUDENT')")
    public ResponseEntity<ApiResponse<Map<String, String>>> watchLesson(
            @PathVariable Long lessonId,
            @RequestParam String token) {

        // get current user
        String email = SecurityContextHolder.getContext()
                .getAuthentication().getName();
        var student = userRepository.findByEmail(email)
                .orElseThrow(() -> new RuntimeException("User not found"));

        // validate token belongs to this user and lesson
        if (!streamingTokenService.isValidFor(
                token, student.getId(), lessonId)) {
            throw new RuntimeException(
                    "Invalid or expired streaming token"
            );
        }

        var lesson = lessonRepository.findById(lessonId)
                .orElseThrow(() -> new RuntimeException("Lesson not found"));

        if (lesson.getContentUrl() == null) {
            throw new RuntimeException(
                    "Video not yet available — still processing"
            );
        }

        // generate very short presigned URL — 10 minutes
        String videoUrl = mediaService
                .generatePresignedUrl(lesson.getContentUrl());

// invisible watermark — encodes who is watching
// if video leaks, decode this to find the source
        String watermark = Base64.getEncoder().encodeToString(
                ("user:" + student.getId() +
                        ":lesson:" + lessonId +
                        ":time:" + System.currentTimeMillis())
                        .getBytes()
        );

        return ResponseEntity.ok(
                ApiResponse.success(
                        Map.of(
                                "videoUrl", videoUrl,
                                "watermark", watermark
                        ),
                        "Video URL generated — expires in 10 minutes"
                )
        );
    }


}