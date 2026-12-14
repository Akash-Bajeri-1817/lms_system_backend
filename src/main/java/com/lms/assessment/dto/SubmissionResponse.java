package com.lms.assessment.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SubmissionResponse {
    private Long id;
    private Long quizId;
    private String quizTitle;
    private Long studentId;
    private String studentName;
    private String studentEmail;
    private Integer score;
    private Integer totalMarks;
    private Integer totalQuestions;
    private Integer attempted;
    private BigDecimal percentage;
    private boolean passed;
    private LocalDateTime submittedAt;
    private List<SubmissionAnswerResponse> answers;
}
