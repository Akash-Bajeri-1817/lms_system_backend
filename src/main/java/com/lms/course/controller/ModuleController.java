package com.lms.course.controller;

import com.lms.common.ApiResponse;
import com.lms.course.dto.LessonRequest;
import com.lms.course.dto.LessonResponse;
import com.lms.course.dto.ModuleRequest;
import com.lms.course.dto.ModuleResponse;
import com.lms.course.dto.ReorderRequest;
import com.lms.course.service.ModuleService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/modules")
@RequiredArgsConstructor
@Tag(name = "Modules", description = "Course module and lesson CRUD and reordering endpoints")
public class ModuleController {

    private final ModuleService moduleService;

    @Operation(summary = "Create a module inside a course")
    @PostMapping("/course/{courseId}")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<ModuleResponse>> createModule(
            @PathVariable Long courseId,
            @RequestBody @Valid ModuleRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(
                        moduleService.createModule(courseId, request),
                        "Module created successfully"
                ));
    }

    @Operation(summary = "Get ordered curriculum modules and lessons for a course")
    @GetMapping("/course/{courseId}")
    public ResponseEntity<ApiResponse<List<ModuleResponse>>> getModulesByCourse(
            @PathVariable Long courseId) {
        return ResponseEntity.ok(
                ApiResponse.success(moduleService.getModulesByCourse(courseId), "Modules retrieved")
        );
    }

    @Operation(summary = "Update a module")
    @PutMapping("/{moduleId}")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<ModuleResponse>> updateModule(
            @PathVariable Long moduleId,
            @RequestBody @Valid ModuleRequest request) {
        return ResponseEntity.ok(
                ApiResponse.success(moduleService.updateModule(moduleId, request), "Module updated successfully")
        );
    }

    @Operation(summary = "Delete a module")
    @DeleteMapping("/{moduleId}")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<Void>> deleteModule(@PathVariable Long moduleId) {
        moduleService.deleteModule(moduleId);
        return ResponseEntity.ok(
                ApiResponse.success(null, "Module deleted successfully")
        );
    }

    @Operation(summary = "Reorder modules within a course")
    @PatchMapping("/course/{courseId}/reorder")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<List<ModuleResponse>>> reorderModules(
            @PathVariable Long courseId,
            @RequestBody @Valid ReorderRequest request) {
        return ResponseEntity.ok(
                ApiResponse.success(moduleService.reorderModules(courseId, request), "Modules reordered")
        );
    }

    @Operation(summary = "Create a lesson inside a module")
    @PostMapping("/{moduleId}/lessons")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<LessonResponse>> createLesson(
            @PathVariable Long moduleId,
            @RequestBody @Valid LessonRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(
                        moduleService.createLesson(moduleId, request),
                        "Lesson created successfully"
                ));
    }

    @Operation(summary = "Update a lesson")
    @PutMapping("/lessons/{lessonId}")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<LessonResponse>> updateLesson(
            @PathVariable Long lessonId,
            @RequestBody @Valid LessonRequest request) {
        return ResponseEntity.ok(
                ApiResponse.success(moduleService.updateLesson(lessonId, request), "Lesson updated successfully")
        );
    }

    @Operation(summary = "Delete a lesson")
    @DeleteMapping("/lessons/{lessonId}")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<Void>> deleteLesson(@PathVariable Long lessonId) {
        moduleService.deleteLesson(lessonId);
        return ResponseEntity.ok(
                ApiResponse.success(null, "Lesson deleted successfully")
        );
    }

    @Operation(summary = "Reorder lessons within a module")
    @PatchMapping("/{moduleId}/lessons/reorder")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<List<LessonResponse>>> reorderLessons(
            @PathVariable Long moduleId,
            @RequestBody @Valid ReorderRequest request) {
        return ResponseEntity.ok(
                ApiResponse.success(moduleService.reorderLessons(moduleId, request), "Lessons reordered")
        );
    }
}
