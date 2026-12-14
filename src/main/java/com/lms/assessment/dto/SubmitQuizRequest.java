package com.lms.assessment.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.Map;

@Data
public class SubmitQuizRequest {

    @NotNull(message = "Answers map is required")
    private Map<Long, Long> answers;
}
