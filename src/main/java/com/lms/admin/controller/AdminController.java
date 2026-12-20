package com.lms.admin.controller;

import com.lms.admin.dto.AdminAuditLogResponse;
import com.lms.admin.dto.AdminUserResponse;
import com.lms.admin.dto.PlatformAnalyticsResponse;
import com.lms.admin.dto.UpdateUserStatusRequest;
import com.lms.admin.service.AdminService;
import com.lms.common.ApiResponse;
import com.lms.common.PageResponse;
import com.lms.user.entity.Role;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Admin", description = "Platform analytics, user moderation, and audit logs")
public class AdminController {

    private final AdminService adminService;

    @Operation(summary = "Get platform-wide analytics metrics")
    @GetMapping("/analytics")
    public ResponseEntity<ApiResponse<PlatformAnalyticsResponse>> getPlatformAnalytics() {
        return ResponseEntity.ok(
                ApiResponse.success(adminService.getPlatformAnalytics(), "Platform analytics retrieved"));
    }

    @Operation(summary = "List users with optional role and enabled status filters")
    @GetMapping("/users")
    public ResponseEntity<ApiResponse<PageResponse<AdminUserResponse>>> getUsers(
            @RequestParam(required = false) Role role,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ResponseEntity.ok(
                ApiResponse.success(adminService.getUsers(role, enabled, page, size), "Users retrieved"));
    }

    @Operation(summary = "Enable or disable a user account and revoke tokens when disabled")
    @PatchMapping("/users/{userId}/status")
    public ResponseEntity<ApiResponse<AdminUserResponse>> updateUserStatus(
            @PathVariable Long userId,
            @RequestBody @Valid UpdateUserStatusRequest request) {
        return ResponseEntity.ok(
                ApiResponse.success(adminService.updateUserStatus(userId, request), "User status updated"));
    }

    @Operation(summary = "Get paginated admin audit log entries")
    @GetMapping("/audit-logs")
    public ResponseEntity<ApiResponse<PageResponse<AdminAuditLogResponse>>> getAuditLogs(
            @RequestParam(required = false) String action,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(
                ApiResponse.success(adminService.getAuditLogs(action, page, size), "Audit logs retrieved"));
    }
}
