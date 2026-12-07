package com.lms.course.dto;

import com.lms.course.entity.LessonType;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class LessonRequest {

    @NotBlank(message = "Title is required")
    @Size(max = 255, message = "Title must not exceed 255 characters")
    private String title;

    @Size(max = 5000, message = "Description must not exceed 5000 characters")
    private String description;

    @Size(max = 500, message = "Content URL must not exceed 500 characters")
    private String contentUrl;

    @NotNull(message = "Lesson type is required")
    private LessonType type;

    @Min(value = 0, message = "Duration cannot be negative")
    private Integer duration = 0;

    private boolean free = false;
}
