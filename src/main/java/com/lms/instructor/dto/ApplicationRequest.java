package com.lms.instructor.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class ApplicationRequest {

    @NotBlank(message = "Expertise is required")
    @Size(max = 255, message = "Expertise must not exceed 255 characters")
    private String expertise;

    @NotBlank(message = "Experience is required")
    @Size(max = 5000, message = "Experience must not exceed 5000 characters")
    private String experience;

    @NotBlank(message = "Reason is required")
    @Size(max = 5000, message = "Reason must not exceed 5000 characters")
    private String reason;
}
