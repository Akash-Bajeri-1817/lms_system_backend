package com.lms.progress.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CourseProgressResponse {
    private Long courseId;
    private String courseTitle;
    private long totalLessons;
    private long completedLessons;
    private long totalQuizzes;
    private long passedQuizzes;
    private boolean allQuizzesPassed;
    private double progressPercentage;
    private boolean courseCompleted;
    private CertificateResponse certificate;
    private List<LessonProgressResponse> lessonProgress;
}
