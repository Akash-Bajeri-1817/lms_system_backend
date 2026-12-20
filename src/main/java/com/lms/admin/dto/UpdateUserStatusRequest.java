package com.lms.admin.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class UpdateUserStatusRequest {

    @NotNull(message = "enabled flag is required")
    private Boolean enabled;

    @Size(max = 500, message = "Reason must not exceed 500 characters")
    private String reason;
}
