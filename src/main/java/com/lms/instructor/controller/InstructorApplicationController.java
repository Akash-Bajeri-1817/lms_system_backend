package com.lms.instructor.controller;

import com.lms.common.ApiResponse;
import com.lms.common.PageResponse;
import com.lms.instructor.dto.ApplicationRequest;
import com.lms.instructor.dto.ApplicationResponse;
import com.lms.instructor.dto.ReviewRequest;
import com.lms.instructor.entity.ApplicationStatus;
import com.lms.instructor.service.InstructorApplicationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/instructor-applications")
@RequiredArgsConstructor
@Tag(name = "Instructor Applications", description = "Submit and review instructor applications")
public class InstructorApplicationController {

    private final InstructorApplicationService applicationService;

    @Operation(summary = "Submit or resubmit an instructor application")
    @PostMapping
    @PreAuthorize("hasRole('STUDENT')")
    public ResponseEntity<ApiResponse<ApplicationResponse>> apply(
            @RequestBody @Valid ApplicationRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(
                        applicationService.apply(request),
                        "Application submitted successfully"
                ));
    }

    @Operation(summary = "Get current user's instructor application")
    @GetMapping("/my")
    @PreAuthorize("hasAnyRole('STUDENT', 'INSTRUCTOR')")
    public ResponseEntity<ApiResponse<ApplicationResponse>> getMyApplication() {
        return ResponseEntity.ok(
                ApiResponse.success(applicationService.getMyApplication(), "Application retrieved")
        );
    }

    @Operation(summary = "Get paginated instructor applications (admin only)")
    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<ApiResponse<PageResponse<ApplicationResponse>>> getApplications(
            @RequestParam(required = false) ApplicationStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ResponseEntity.ok(
                ApiResponse.success(applicationService.getApplications(status, page, size), "Applications retrieved")
        );
    }

    @Operation(summary = "Get paginated pending instructor applications (admin only)")
    @GetMapping("/pending")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<ApiResponse<PageResponse<ApplicationResponse>>> getPendingApplications(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ResponseEntity.ok(
                ApiResponse.success(applicationService.getPendingApplications(page, size), "Pending applications retrieved")
        );
    }

    @Operation(summary = "Review (approve/reject) an instructor application")
    @PatchMapping("/{id}/review")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<ApiResponse<ApplicationResponse>> review(
            @PathVariable Long id,
            @RequestBody @Valid ReviewRequest request) {
        return ResponseEntity.ok(
                ApiResponse.success(
                        applicationService.reviewApplication(id, request),
                        "Application reviewed successfully"
                )
        );
    }
}
