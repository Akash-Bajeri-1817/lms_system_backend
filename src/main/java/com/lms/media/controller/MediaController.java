package com.lms.media.controller;

import com.lms.common.ApiResponse;
import com.lms.media.service.MediaService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Map;

@RestController
@RequestMapping("/api/media")
@RequiredArgsConstructor
@Tag(name = "Media", description = "Media uploads, access control, and HLS video streaming endpoints")
public class MediaController {

    private static final String HLS_MEDIA_TYPE = "application/vnd.apple.mpegurl";

    private final MediaService mediaService;

    @Operation(summary = "Upload course thumbnail (course owner or admin)")
    @PostMapping(value = "/courses/{courseId}/thumbnail", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<Map<String, String>>> uploadThumbnail(
            @PathVariable Long courseId,
            @RequestPart("file") MultipartFile file) throws IOException {
        String key = mediaService.uploadThumbnail(courseId, file);
        return ResponseEntity.ok(ApiResponse.success(Map.of("fileKey", key), "Thumbnail uploaded successfully"));
    }

    @Operation(summary = "Upload lesson video and trigger async HLS transcoding (course owner or admin)")
    @PostMapping(value = "/lessons/{lessonId}/video", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<Map<String, String>>> uploadVideo(
            @PathVariable Long lessonId,
            @RequestPart("file") MultipartFile file) throws IOException {
        String key = mediaService.uploadVideo(lessonId, file);
        return ResponseEntity.ok(ApiResponse.success(
                Map.of("fileKey", key, "mediaStatus", "PROCESSING"),
                "Video uploaded successfully — transcoding queued"
        ));
    }

    @Operation(summary = "Upload lesson document attachment (course owner or admin)")
    @PostMapping(value = "/lessons/{lessonId}/attachment", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<Map<String, String>>> uploadAttachment(
            @PathVariable Long lessonId,
            @RequestPart("file") MultipartFile file) throws IOException {
        String key = mediaService.uploadAttachment(lessonId, file);
        return ResponseEntity.ok(ApiResponse.success(Map.of("fileKey", key), "Attachment uploaded successfully"));
    }

    @Operation(summary = "Get lesson media transcoding status")
    @GetMapping("/lessons/{lessonId}/status")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getMediaStatus(@PathVariable Long lessonId) {
        return ResponseEntity.ok(ApiResponse.success(
                mediaService.getLessonMediaStatus(lessonId),
                "Media status retrieved"
        ));
    }

    @Operation(summary = "Get presigned thumbnail URL for a published course (public) or draft course (owner/admin)")
    @GetMapping("/courses/{courseId}/thumbnail")
    public ResponseEntity<ApiResponse<Map<String, String>>> getCourseThumbnail(@PathVariable Long courseId) {
        String url = mediaService.getCourseThumbnailUrl(courseId);
        return ResponseEntity.ok(ApiResponse.success(
                Map.of("url", url),
                "Thumbnail URL generated — expires in " + mediaService.getPresignedUrlExpiryMinutes() + " minutes"
        ));
    }

    @Operation(summary = "Get authorized short-lived access URL for a file key")
    @GetMapping("/access")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Map<String, String>>> getAccessUrl(@RequestParam String fileKey) {
        String url = mediaService.getAuthorizedAccessUrl(fileKey);
        return ResponseEntity.ok(ApiResponse.success(
                Map.of("url", url),
                "Access URL generated — expires in " + mediaService.getPresignedUrlExpiryMinutes() + " minutes"
        ));
    }

    @Operation(summary = "Get tokenized HLS stream URL for an authorized learner or course owner")
    @GetMapping("/lessons/{lessonId}/stream")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Map<String, String>>> getStreamUrl(@PathVariable Long lessonId) {
        return ResponseEntity.ok(ApiResponse.success(
                mediaService.generateStreamInfo(lessonId),
                "Stream URL generated"
        ));
    }

    @Operation(summary = "Get short-lived user-bound streaming token for a lesson")
    @GetMapping("/lessons/{lessonId}/stream-token")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Map<String, String>>> getStreamingToken(@PathVariable Long lessonId) {
        return ResponseEntity.ok(ApiResponse.success(
                mediaService.issueStreamingToken(lessonId),
                "Streaming token generated"
        ));
    }

    @Operation(summary = "Exchange streaming token for tokenized HLS playlist URL and watermark")
    @GetMapping("/lessons/{lessonId}/watch")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Map<String, String>>> watchLesson(
            @PathVariable Long lessonId,
            @RequestParam String token) {
        return ResponseEntity.ok(ApiResponse.success(
                mediaService.watchLesson(lessonId, token),
                "Video URL generated — expires in " + mediaService.getPresignedUrlExpiryMinutes() + " minutes"
        ));
    }

    @Operation(summary = "Serve HLS master playlist rewritten with tokenized variant URLs")
    @GetMapping(value = "/lessons/{lessonId}/hls/master.m3u8", produces = HLS_MEDIA_TYPE)
    public ResponseEntity<String> getMasterPlaylist(
            @PathVariable Long lessonId,
            @RequestParam String token) {
        String playlist = mediaService.getRewrittenMasterPlaylist(lessonId, token);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(HLS_MEDIA_TYPE))
                .body(playlist);
    }

    @Operation(summary = "Serve HLS variant playlist rewritten with presigned S3 segment URLs")
    @GetMapping(value = "/lessons/{lessonId}/hls/{variant}/index.m3u8", produces = HLS_MEDIA_TYPE)
    public ResponseEntity<String> getVariantPlaylist(
            @PathVariable Long lessonId,
            @PathVariable String variant,
            @RequestParam String token) {
        String playlist = mediaService.getRewrittenVariantPlaylist(lessonId, variant, token);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(HLS_MEDIA_TYPE))
                .body(playlist);
    }
}
