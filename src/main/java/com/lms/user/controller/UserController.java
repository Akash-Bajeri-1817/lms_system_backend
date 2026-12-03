package com.lms.user.controller;

import com.lms.common.ApiResponse;
import com.lms.user.dto.ChangePasswordRequest;
import com.lms.user.dto.UpdateProfileRequest;
import com.lms.user.dto.UserProfileResponse;
import com.lms.user.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
@Tag(name = "Users", description = "Authenticated user profile and password management")
public class UserController {

    private final UserService userService;

    @Operation(summary = "Get current authenticated user profile")
    @GetMapping("/me")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<UserProfileResponse>> getMyProfile() {
        return ResponseEntity.ok(
                ApiResponse.success(userService.getMyProfile(), "Profile retrieved successfully")
        );
    }

    @Operation(summary = "Update current authenticated user profile")
    @PatchMapping("/me")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<UserProfileResponse>> updateMyProfile(
            @RequestBody @Valid UpdateProfileRequest request) {
        return ResponseEntity.ok(
                ApiResponse.success(userService.updateMyProfile(request), "Profile updated successfully")
        );
    }

    @Operation(summary = "Change current authenticated user password")
    @PostMapping("/me/change-password")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Void>> changePassword(
            @RequestBody @Valid ChangePasswordRequest request) {
        userService.changePassword(request);
        return ResponseEntity.ok(
                ApiResponse.success(null, "Password changed successfully")
        );
    }
}
