package com.lms.admin.service;

import com.lms.admin.dto.AdminAuditLogResponse;
import com.lms.admin.dto.AdminUserResponse;
import com.lms.admin.dto.PlatformAnalyticsResponse;
import com.lms.admin.dto.UpdateUserStatusRequest;
import com.lms.admin.entity.AdminAuditLog;
import com.lms.admin.repository.AdminAuditLogRepository;
import com.lms.assessment.repository.QuizRepository;
import com.lms.common.PageResponse;
import com.lms.course.entity.CourseStatus;
import com.lms.course.repository.CourseRepository;
import com.lms.course.service.CourseAccessHelper;
import com.lms.enrollment.entity.EnrollmentStatus;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.exception.BusinessValidationException;
import com.lms.exception.ResourceNotFoundException;
import com.lms.instructor.entity.ApplicationStatus;
import com.lms.instructor.repository.InstructorApplicationRepository;
import com.lms.payment.entity.PaymentStatus;
import com.lms.payment.repository.PaymentRepository;
import com.lms.progress.repository.CertificateRepository;
import com.lms.review.repository.ReviewRepository;
import com.lms.user.entity.Role;
import com.lms.user.entity.User;
import com.lms.user.repository.RefreshTokenRepository;
import com.lms.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

/**
 * Provides platform-wide analytics, user account moderation, and audit log queries for administrators.
 */
@Service
@RequiredArgsConstructor
public class AdminService {

    private static final int MAX_PAGE_SIZE = 50;

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final CourseRepository courseRepository;
    private final EnrollmentRepository enrollmentRepository;
    private final InstructorApplicationRepository applicationRepository;
    private final PaymentRepository paymentRepository;
    private final QuizRepository quizRepository;
    private final CertificateRepository certificateRepository;
    private final ReviewRepository reviewRepository;
    private final AdminAuditLogRepository auditLogRepository;
    private final AdminAuditService adminAuditService;
    private final CourseAccessHelper courseAccessHelper;

    @Transactional(readOnly = true)
    public PlatformAnalyticsResponse getPlatformAnalytics() {
        long totalUsers = userRepository.count();
        long activeUsers = userRepository.countByEnabled(true);
        BigDecimal totalRevenue = paymentRepository.sumAmountByStatus(PaymentStatus.SUCCESS);

        return PlatformAnalyticsResponse.builder()
                .totalUsers(totalUsers)
                .activeUsers(activeUsers)
                .disabledUsers(totalUsers - activeUsers)
                .totalStudents(userRepository.countByRole(Role.STUDENT))
                .totalInstructors(userRepository.countByRole(Role.INSTRUCTOR))
                .totalAdmins(userRepository.countByRole(Role.ADMIN))
                .totalCourses(courseRepository.count())
                .publishedCourses(courseRepository.countByStatus(CourseStatus.PUBLISHED))
                .draftCourses(courseRepository.countByStatus(CourseStatus.DRAFT))
                .archivedCourses(courseRepository.countByStatus(CourseStatus.ARCHIVED))
                .activeEnrollments(enrollmentRepository.countByStatus(EnrollmentStatus.ACTIVE))
                .completedEnrollments(enrollmentRepository.countByStatus(EnrollmentStatus.COMPLETED))
                .totalEnrollments(enrollmentRepository.countByStatusNot(EnrollmentStatus.DROPPED))
                .pendingInstructorApplications(applicationRepository.countByStatus(ApplicationStatus.PENDING))
                .successfulPayments(paymentRepository.countByStatus(PaymentStatus.SUCCESS))
                .totalRevenue(totalRevenue != null ? totalRevenue : BigDecimal.ZERO)
                .totalQuizzes(quizRepository.count())
                .totalCertificates(certificateRepository.count())
                .totalReviews(reviewRepository.count())
                .build();
    }

    @Transactional(readOnly = true)
    public PageResponse<AdminUserResponse> getUsers(Role role, Boolean enabled, int page, int size) {
        Pageable pageable = PageRequest.of(
                Math.max(0, page),
                Math.min(Math.max(size, 1), MAX_PAGE_SIZE),
                Sort.by("createdAt").descending()
        );

        Page<User> users;
        if (role != null && enabled != null) {
            users = userRepository.findByRoleAndEnabled(role, enabled, pageable);
        } else if (role != null) {
            users = userRepository.findByRole(role, pageable);
        } else if (enabled != null) {
            users = userRepository.findByEnabled(enabled, pageable);
        } else {
            users = userRepository.findAll(pageable);
        }

        return PageResponse.from(users.map(this::mapUser));
    }

    @Transactional
    public AdminUserResponse updateUserStatus(Long userId, UpdateUserStatusRequest request) {
        User actor = courseAccessHelper.getCurrentUser();
        if (actor.getId().equals(userId)) {
            throw new BusinessValidationException("You cannot change your own account status");
        }

        User target = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        boolean targetEnabled = request.getEnabled();
        target.setEnabled(targetEnabled);
        User saved = userRepository.save(target);

        if (!targetEnabled) {
            refreshTokenRepository.revokeAllActiveByUserId(userId);
        }

        String action = targetEnabled ? "USER_ENABLED" : "USER_DISABLED";
        String details = request.getReason() != null && !request.getReason().isBlank()
                ? request.getReason().trim()
                : "Account status changed to enabled=" + targetEnabled;
        adminAuditService.record(actor, action, "USER", userId, details);

        return mapUser(saved);
    }

    @Transactional(readOnly = true)
    public PageResponse<AdminAuditLogResponse> getAuditLogs(String action, int page, int size) {
        Pageable pageable = PageRequest.of(Math.max(0, page), Math.min(Math.max(size, 1), MAX_PAGE_SIZE));
        Page<AdminAuditLog> logs = action != null && !action.isBlank()
                ? auditLogRepository.findByActionOrderByCreatedAtDesc(action.trim(), pageable)
                : auditLogRepository.findAllByOrderByCreatedAtDesc(pageable);
        return PageResponse.from(logs.map(this::mapAudit));
    }

    private AdminUserResponse mapUser(User u) {
        return AdminUserResponse.builder()
                .id(u.getId())
                .firstName(u.getFirstName())
                .lastName(u.getLastName())
                .email(u.getEmail())
                .role(u.getRole())
                .enabled(u.isEnabled())
                .createdAt(u.getCreatedAt())
                .build();
    }

    private AdminAuditLogResponse mapAudit(AdminAuditLog log) {
        return AdminAuditLogResponse.builder()
                .id(log.getId())
                .actorId(log.getActorId())
                .actorEmail(log.getActorEmail())
                .action(log.getAction())
                .targetType(log.getTargetType())
                .targetId(log.getTargetId())
                .details(log.getDetails())
                .createdAt(log.getCreatedAt())
                .build();
    }
}
