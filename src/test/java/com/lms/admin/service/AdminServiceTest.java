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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdminServiceTest {

    @Mock private UserRepository userRepository;
    @Mock private RefreshTokenRepository refreshTokenRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private EnrollmentRepository enrollmentRepository;
    @Mock private InstructorApplicationRepository applicationRepository;
    @Mock private PaymentRepository paymentRepository;
    @Mock private QuizRepository quizRepository;
    @Mock private CertificateRepository certificateRepository;
    @Mock private ReviewRepository reviewRepository;
    @Mock private AdminAuditLogRepository auditLogRepository;
    @Mock private AdminAuditService adminAuditService;
    @Mock private CourseAccessHelper courseAccessHelper;

    @InjectMocks
    private AdminService adminService;

    private User admin;
    private User student;

    @BeforeEach
    void setUp() {
        admin = User.builder().id(1L).email("admin@lms.local").firstName("Sys").lastName("Admin").role(Role.ADMIN).enabled(true).build();
        student = User.builder().id(25L).email("stud@lms.local").firstName("Sam").lastName("Lee").role(Role.STUDENT).enabled(true).build();
    }

    @Test
    void getPlatformAnalytics_aggregatesCountsAndRevenue() {
        when(userRepository.count()).thenReturn(10L);
        when(userRepository.countByEnabled(true)).thenReturn(9L);
        when(userRepository.countByRole(Role.STUDENT)).thenReturn(7L);
        when(userRepository.countByRole(Role.INSTRUCTOR)).thenReturn(2L);
        when(userRepository.countByRole(Role.ADMIN)).thenReturn(1L);
        when(courseRepository.count()).thenReturn(5L);
        when(courseRepository.countByStatus(CourseStatus.PUBLISHED)).thenReturn(3L);
        when(courseRepository.countByStatus(CourseStatus.DRAFT)).thenReturn(1L);
        when(courseRepository.countByStatus(CourseStatus.ARCHIVED)).thenReturn(1L);
        when(enrollmentRepository.countByStatus(EnrollmentStatus.ACTIVE)).thenReturn(12L);
        when(enrollmentRepository.countByStatus(EnrollmentStatus.COMPLETED)).thenReturn(4L);
        when(enrollmentRepository.countByStatusNot(EnrollmentStatus.DROPPED)).thenReturn(16L);
        when(applicationRepository.countByStatus(ApplicationStatus.PENDING)).thenReturn(2L);
        when(paymentRepository.countByStatus(PaymentStatus.SUCCESS)).thenReturn(6L);
        when(paymentRepository.sumAmountByStatus(PaymentStatus.SUCCESS)).thenReturn(BigDecimal.valueOf(2994.00));
        when(quizRepository.count()).thenReturn(8L);
        when(certificateRepository.count()).thenReturn(4L);
        when(reviewRepository.count()).thenReturn(11L);

        PlatformAnalyticsResponse analytics = adminService.getPlatformAnalytics();

        assertThat(analytics.getTotalUsers()).isEqualTo(10L);
        assertThat(analytics.getDisabledUsers()).isEqualTo(1L);
        assertThat(analytics.getPublishedCourses()).isEqualTo(3L);
        assertThat(analytics.getTotalRevenue()).isEqualByComparingTo("2994.00");
        assertThat(analytics.getPendingInstructorApplications()).isEqualTo(2L);
    }

    @Test
    void updateUserStatus_preventsSelfDisableRevokesTokensAndAudits() {
        UpdateUserStatusRequest req = new UpdateUserStatusRequest();
        req.setEnabled(false);
        req.setReason("Policy violation");

        when(courseAccessHelper.getCurrentUser()).thenReturn(admin);

        assertThatThrownBy(() -> adminService.updateUserStatus(1L, req))
                .isInstanceOf(BusinessValidationException.class)
                .hasMessageContaining("own account");

        when(userRepository.findById(25L)).thenReturn(Optional.of(student));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        AdminUserResponse res = adminService.updateUserStatus(25L, req);

        assertThat(res.isEnabled()).isFalse();
        verify(refreshTokenRepository).revokeAllActiveByUserId(25L);
        verify(adminAuditService).record(admin, "USER_DISABLED", "USER", 25L, "Policy violation");
    }

    @Test
    void getUsersAndAuditLogs_supportFiltersAndPagination() {
        when(userRepository.findByRoleAndEnabled(eq(Role.STUDENT), eq(true), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(student)));
        PageResponse<AdminUserResponse> users = adminService.getUsers(Role.STUDENT, true, 0, 10);
        assertThat(users.getTotalElements()).isEqualTo(1L);

        AdminAuditLog logEntry = AdminAuditLog.builder()
                .id(9L).actorId(1L).actorEmail("admin@lms.local")
                .action("USER_DISABLED").targetType("USER").targetId(25L).details("Spam").build();
        when(auditLogRepository.findByActionOrderByCreatedAtDesc(eq("USER_DISABLED"), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(logEntry)));

        PageResponse<AdminAuditLogResponse> logs = adminService.getAuditLogs("USER_DISABLED", 0, 20);
        assertThat(logs.getContent()).hasSize(1);
        assertThat(logs.getContent().get(0).getAction()).isEqualTo("USER_DISABLED");
    }
}
