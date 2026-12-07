package com.lms.course.dto;

import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

import java.util.List;

@Data
public class ReorderRequest {

    @NotEmpty(message = "Ordered IDs must not be empty")
    private List<Long> orderedIds;
}
