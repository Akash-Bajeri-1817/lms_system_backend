package com.lms.course.controller;

import com.lms.common.ApiResponse;
import com.lms.common.PageResponse;
import com.lms.course.dto.CourseDetailResponse;
import com.lms.course.dto.CourseRequest;
import com.lms.course.dto.CourseResponse;
import com.lms.course.entity.CourseStatus;
import com.lms.course.service.CourseService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/courses")
@RequiredArgsConstructor
@Tag(name = "Courses", description = "Course catalog, creation, lifecycle, and detail endpoints")
public class CourseController {

    private final CourseService courseService;

    @Operation(summary = "Create a new draft course")
    @PostMapping
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<CourseResponse>> createCourse(
            @RequestBody @Valid CourseRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(courseService.createCourse(request), "Course created successfully"));
    }

    @Operation(summary = "Get paginated list of published courses")
    @GetMapping("/published")
    public ResponseEntity<ApiResponse<PageResponse<CourseResponse>>> getPublishedCourses(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ResponseEntity.ok(
                ApiResponse.success(courseService.getPublishedCourses(page, size), "Published courses retrieved")
        );
    }

    @Operation(summary = "Get courses created by the current instructor")
    @GetMapping("/my")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<PageResponse<CourseResponse>>> getMyCourses(
            @RequestParam(required = false) CourseStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ResponseEntity.ok(
                ApiResponse.success(courseService.getMyCourses(status, page, size), "My courses retrieved")
        );
    }

    @Operation(summary = "Get paginated list of all courses (admin only)")
    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<ApiResponse<PageResponse<CourseResponse>>> getAllCourses(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ResponseEntity.ok(
                ApiResponse.success(courseService.getAllCourses(page, size), "All courses retrieved")
        );
    }

    @Operation(summary = "Get course details with curriculum by ID")
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<CourseDetailResponse>> getCourseById(@PathVariable Long id) {
        return ResponseEntity.ok(
                ApiResponse.success(courseService.getCourseById(id), "Course retrieved")
        );
    }

    @Operation(summary = "Get course details with curriculum by slug")
    @GetMapping("/slug/{slug}")
    public ResponseEntity<ApiResponse<CourseDetailResponse>> getCourseBySlug(@PathVariable String slug) {
        return ResponseEntity.ok(
                ApiResponse.success(courseService.getCourseBySlug(slug), "Course retrieved")
        );
    }

    @Operation(summary = "Update a course (owner or admin)")
    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<CourseResponse>> updateCourse(
            @PathVariable Long id,
            @RequestBody @Valid CourseRequest request) {
        return ResponseEntity.ok(
                ApiResponse.success(courseService.updateCourse(id, request), "Course updated successfully")
        );
    }

    @Operation(summary = "Publish a course (owner or admin)")
    @PatchMapping("/{id}/publish")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<CourseResponse>> publishCourse(@PathVariable Long id) {
        return ResponseEntity.ok(
                ApiResponse.success(courseService.publishCourse(id), "Course published successfully")
        );
    }

    @Operation(summary = "Archive a course (owner or admin)")
    @PatchMapping("/{id}/archive")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<CourseResponse>> archiveCourse(@PathVariable Long id) {
        return ResponseEntity.ok(
                ApiResponse.success(courseService.archiveCourse(id), "Course archived successfully")
        );
    }

    @Operation(summary = "Delete an unused course (owner or admin)")
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<Void>> deleteCourse(@PathVariable Long id) {
        courseService.deleteCourse(id);
        return ResponseEntity.ok(
                ApiResponse.success(null, "Course deleted successfully")
        );
    }
}
