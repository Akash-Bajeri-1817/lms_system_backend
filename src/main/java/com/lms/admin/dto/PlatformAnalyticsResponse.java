package com.lms.admin.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PlatformAnalyticsResponse {
    private long totalUsers;
    private long activeUsers;
    private long disabledUsers;
    private long totalStudents;
    private long totalInstructors;
    private long totalAdmins;
    private long totalCourses;
    private long publishedCourses;
    private long draftCourses;
    private long archivedCourses;
    private long activeEnrollments;
    private long completedEnrollments;
    private long totalEnrollments;
    private long pendingInstructorApplications;
    private long successfulPayments;
    private BigDecimal totalRevenue;
    private long totalQuizzes;
    private long totalCertificates;
    private long totalReviews;
}
