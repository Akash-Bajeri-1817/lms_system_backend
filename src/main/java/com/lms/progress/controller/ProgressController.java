package com.lms.progress.controller;

import com.lms.common.ApiResponse;
import com.lms.progress.dto.CertificateResponse;
import com.lms.progress.dto.CourseProgressResponse;
import com.lms.progress.dto.LessonProgressRequest;
import com.lms.progress.dto.LessonProgressResponse;
import com.lms.progress.service.ProgressService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/progress")
@RequiredArgsConstructor
@Tag(name = "Progress", description = "Lesson progress tracking and course completion certificates")
public class ProgressController {

    private final ProgressService progressService;

    @Operation(summary = "Update lesson watch time or mark completed")
    @PostMapping("/lessons/{lessonId}")
    @PreAuthorize("hasRole('STUDENT')")
    public ResponseEntity<ApiResponse<LessonProgressResponse>> updateProgress(
            @PathVariable Long lessonId,
            @RequestBody @Valid LessonProgressRequest request) {
        return ResponseEntity.ok(
                ApiResponse.success(progressService.updateProgress(lessonId, request), "Progress updated"));
    }

    @Operation(summary = "Get full progress and certificate status for a course")
    @GetMapping("/courses/{courseId}")
    @PreAuthorize("hasRole('STUDENT')")
    public ResponseEntity<ApiResponse<CourseProgressResponse>> getCourseProgress(@PathVariable Long courseId) {
        return ResponseEntity.ok(
                ApiResponse.success(progressService.getCourseProgress(courseId), "Course progress retrieved"));
    }

    @Operation(summary = "Get all certificates earned by the current student")
    @GetMapping("/certificates")
    @PreAuthorize("hasRole('STUDENT')")
    public ResponseEntity<ApiResponse<List<CertificateResponse>>> getMyCertificates() {
        return ResponseEntity.ok(
                ApiResponse.success(progressService.getMyCertificates(), "Certificates retrieved"));
    }

    @Operation(summary = "Verify a certificate by its certificate number (public)")
    @GetMapping("/certificates/verify/{certificateNumber}")
    public ResponseEntity<ApiResponse<CertificateResponse>> verifyCertificate(
            @PathVariable String certificateNumber) {
        return ResponseEntity.ok(
                ApiResponse.success(progressService.verifyCertificate(certificateNumber), "Certificate is valid"));
    }

    @Operation(summary = "Download certificate PDF (certificate owner or admin)")
    @GetMapping("/certificates/{certificateNumber}/download")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Map<String, String>>> downloadCertificate(
            @PathVariable String certificateNumber) {
        return ResponseEntity.ok(
                ApiResponse.success(
                        progressService.getCertificateDownloadUrl(certificateNumber),
                        "Certificate download URL generated"
                ));
    }
}
