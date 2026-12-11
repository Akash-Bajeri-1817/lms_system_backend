package com.lms.enrollment.controller;

import com.lms.common.ApiResponse;
import com.lms.common.PageResponse;
import com.lms.enrollment.dto.EnrollmentResponse;
import com.lms.enrollment.service.EnrollmentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/enrollments")
@RequiredArgsConstructor
@Tag(name = "Enrollments", description = "Course enrollment, status checks, and drop endpoints")
public class EnrollmentController {

    private final EnrollmentService enrollmentService;

    @Operation(summary = "Enroll in a free published course")
    @PostMapping("/enroll/{courseId}")
    @PreAuthorize("hasRole('STUDENT')")
    public ResponseEntity<ApiResponse<EnrollmentResponse>> enroll(@PathVariable Long courseId) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(enrollmentService.enroll(courseId), "Enrolled in course successfully"));
    }

    @Operation(summary = "Get current student's paginated enrollments")
    @GetMapping("/my")
    @PreAuthorize("hasRole('STUDENT')")
    public ResponseEntity<ApiResponse<PageResponse<EnrollmentResponse>>> getMyEnrollments(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ResponseEntity.ok(
                ApiResponse.success(enrollmentService.getMyEnrollments(page, size), "Enrollments retrieved")
        );
    }

    @Operation(summary = "Check whether the current user is enrolled in a course")
    @GetMapping("/check/{courseId}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Map<String, Object>>> checkEnrollment(@PathVariable Long courseId) {
        return ResponseEntity.ok(
                ApiResponse.success(enrollmentService.checkEnrollment(courseId), "Enrollment status retrieved")
        );
    }

    @Operation(summary = "Get paginated enrollments for a course (owner instructor or admin)")
    @GetMapping("/course/{courseId}")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<PageResponse<EnrollmentResponse>>> getCourseEnrollments(
            @PathVariable Long courseId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ResponseEntity.ok(
                ApiResponse.success(enrollmentService.getCourseEnrollments(courseId, page, size), "Course enrollments retrieved")
        );
    }

    @Operation(summary = "Drop a course enrollment")
    @DeleteMapping("/drop/{courseId}")
    @PreAuthorize("hasRole('STUDENT')")
    public ResponseEntity<ApiResponse<EnrollmentResponse>> dropCourse(@PathVariable Long courseId) {
        return ResponseEntity.ok(
                ApiResponse.success(enrollmentService.dropCourse(courseId), "Course dropped successfully")
        );
    }
}
