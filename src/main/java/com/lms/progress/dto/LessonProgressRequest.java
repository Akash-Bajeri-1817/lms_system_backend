package com.lms.progress.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class LessonProgressRequest {

    @NotNull(message = "Watched seconds is required")
    @Min(value = 0, message = "Watched seconds cannot be negative")
    private Integer watchedSeconds = 0;

    private boolean completed;
}
