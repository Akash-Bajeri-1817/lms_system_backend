package com.lms.assessment.controller;

import com.lms.assessment.dto.QuizRequest;
import com.lms.assessment.dto.QuizResponse;
import com.lms.assessment.dto.SubmissionResponse;
import com.lms.assessment.dto.SubmitQuizRequest;
import com.lms.assessment.service.QuizService;
import com.lms.common.ApiResponse;
import com.lms.common.PageResponse;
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
@RequestMapping("/api/quizzes")
@RequiredArgsConstructor
@Tag(name = "Assessments", description = "Quiz authoring, publishing, student submissions, and results")
public class QuizController {

    private final QuizService quizService;

    @Operation(summary = "Create a quiz for a course (course owner or admin)")
    @PostMapping("/course/{courseId}")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<QuizResponse>> createQuiz(
            @PathVariable Long courseId,
            @RequestBody @Valid QuizRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(quizService.createQuiz(courseId, request), "Quiz created successfully"));
    }

    @Operation(summary = "Update a quiz before any submissions exist (course owner or admin)")
    @PutMapping("/{quizId}")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<QuizResponse>> updateQuiz(
            @PathVariable Long quizId,
            @RequestBody @Valid QuizRequest request) {
        return ResponseEntity.ok(
                ApiResponse.success(quizService.updateQuiz(quizId, request), "Quiz updated successfully"));
    }

    @Operation(summary = "Publish a quiz (course owner or admin)")
    @PatchMapping("/{quizId}/publish")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<QuizResponse>> publishQuiz(@PathVariable Long quizId) {
        return ResponseEntity.ok(
                ApiResponse.success(quizService.publishQuiz(quizId), "Quiz published"));
    }

    @Operation(summary = "Delete a quiz before any submissions exist (course owner or admin)")
    @DeleteMapping("/{quizId}")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<Void>> deleteQuiz(@PathVariable Long quizId) {
        quizService.deleteQuiz(quizId);
        return ResponseEntity.ok(ApiResponse.success(null, "Quiz deleted successfully"));
    }

    @Operation(summary = "List quizzes for a course (enrolled student or course owner/admin)")
    @GetMapping("/course/{courseId}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<List<QuizResponse>>> getQuizzesByCourse(@PathVariable Long courseId) {
        return ResponseEntity.ok(
                ApiResponse.success(quizService.getQuizzesByCourse(courseId), "Quizzes retrieved"));
    }

    @Operation(summary = "Get quiz questions to take (student view — correct answers hidden)")
    @GetMapping("/{quizId}/take")
    @PreAuthorize("hasRole('STUDENT')")
    public ResponseEntity<ApiResponse<QuizResponse>> takeQuiz(@PathVariable Long quizId) {
        return ResponseEntity.ok(
                ApiResponse.success(quizService.getQuizForStudent(quizId), "Quiz retrieved"));
    }

    @Operation(summary = "Get quiz with correct answers (course owner or admin view)")
    @GetMapping("/{quizId}/review")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<QuizResponse>> reviewQuiz(@PathVariable Long quizId) {
        return ResponseEntity.ok(
                ApiResponse.success(quizService.getQuizForInstructor(quizId), "Quiz retrieved"));
    }

    @Operation(summary = "Submit quiz answers (actively enrolled student)")
    @PostMapping("/{quizId}/submit")
    @PreAuthorize("hasRole('STUDENT')")
    public ResponseEntity<ApiResponse<SubmissionResponse>> submitQuiz(
            @PathVariable Long quizId,
            @RequestBody @Valid SubmitQuizRequest request) {
        return ResponseEntity.ok(
                ApiResponse.success(quizService.submitQuiz(quizId, request), "Quiz submitted successfully"));
    }

    @Operation(summary = "Get my submission result and answer breakdown")
    @GetMapping("/{quizId}/my-result")
    @PreAuthorize("hasRole('STUDENT')")
    public ResponseEntity<ApiResponse<SubmissionResponse>> getMyResult(@PathVariable Long quizId) {
        return ResponseEntity.ok(
                ApiResponse.success(quizService.getMyResult(quizId), "Quiz result retrieved"));
    }

    @Operation(summary = "Get paginated student results for a quiz (course owner or admin)")
    @GetMapping("/{quizId}/results")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<PageResponse<SubmissionResponse>>> getQuizResults(
            @PathVariable Long quizId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ResponseEntity.ok(
                ApiResponse.success(quizService.getQuizResults(quizId, page, size), "Quiz results retrieved"));
    }
}
