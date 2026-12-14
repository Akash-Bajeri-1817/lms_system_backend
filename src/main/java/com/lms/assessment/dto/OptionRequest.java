package com.lms.assessment.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class OptionRequest {

    @NotBlank(message = "Option text is required")
    @Size(max = 1000, message = "Option text must not exceed 1000 characters")
    private String optionText;

    private boolean correct;
}
