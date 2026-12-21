package com.lms.enrollment.service;

import com.lms.course.entity.Course;
import com.lms.course.entity.CourseStatus;
import com.lms.course.repository.CourseRepository;
import com.lms.course.service.CourseAccessHelper;
import com.lms.enrollment.dto.EnrollmentResponse;
import com.lms.enrollment.entity.Enrollment;
import com.lms.enrollment.entity.EnrollmentStatus;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.exception.BusinessValidationException;
import com.lms.exception.ConflictException;
import com.lms.exception.ForbiddenOperationException;
import com.lms.notification.service.EmailService;
import com.lms.notification.service.EmailTemplateService;
import com.lms.search.service.SearchService;
import com.lms.user.entity.Role;
import com.lms.user.entity.User;
import com.lms.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class EnrollmentServiceTest {

    @Mock private EnrollmentRepository enrollmentRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private UserRepository userRepository;
    @Mock private EmailService emailService;
    @Mock private SearchService searchService;

    private EnrollmentService enrollmentService;
    private User student;
    private User instructor;
    private User otherInstructor;
    private Course freeCourse;

    @BeforeEach
    void setUp() {
        CourseAccessHelper accessHelper = new CourseAccessHelper(
                new com.lms.user.service.CurrentUserService(userRepository), enrollmentRepository);
        enrollmentService = new EnrollmentService(
                enrollmentRepository,
                courseRepository,
                accessHelper,
                emailService,
                new EmailTemplateService(),
                searchService
        );

        instructor = User.builder().id(1L).email("inst@lms.com").firstName("Alice").lastName("Dev").role(Role.INSTRUCTOR).enabled(true).build();
        otherInstructor = User.builder().id(2L).email("other@lms.com").firstName("Bob").lastName("Dev").role(Role.INSTRUCTOR).enabled(true).build();
        student = User.builder().id(10L).email("student@lms.com").firstName("Riya").lastName("Learner").role(Role.STUDENT).enabled(true).build();

        freeCourse = Course.builder()
                .id(100L)
                .title("Free Java")
                .slug("free-java")
                .status(CourseStatus.PUBLISHED)
                .price(BigDecimal.ZERO)
                .instructor(instructor)
                .build();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void authenticateAs(User user) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user.getEmail(), null, user.getAuthorities())
        );
        when(userRepository.findByEmailIgnoreCase(user.getEmail())).thenReturn(Optional.of(user));
    }

    @Test
    void enroll_freePublishedCourse_createsActiveEnrollmentAndUpdatesSearch() {
        authenticateAs(student);
        when(courseRepository.findById(100L)).thenReturn(Optional.of(freeCourse));
        when(enrollmentRepository.findByStudentIdAndCourseId(10L, 100L)).thenReturn(Optional.empty());
        when(enrollmentRepository.save(any(Enrollment.class))).thenAnswer(inv -> {
            Enrollment e = inv.getArgument(0);
            e.setId(55L);
            return e;
        });

        EnrollmentResponse resp = enrollmentService.enroll(100L);

        assertThat(resp.getId()).isEqualTo(55L);
        assertThat(resp.getStatus()).isEqualTo(EnrollmentStatus.ACTIVE);
        verify(searchService).updateStudentCount(100L, 1);
        verify(emailService).sendEmail(eq("student@lms.com"), anyString(), anyString());
    }

    @Test
    void enroll_paidCourse_throwsBusinessValidation() {
        authenticateAs(student);
        freeCourse.setPrice(BigDecimal.valueOf(499));
        when(courseRepository.findById(100L)).thenReturn(Optional.of(freeCourse));

        assertThatThrownBy(() -> enrollmentService.enroll(100L))
                .isInstanceOf(BusinessValidationException.class)
                .hasMessageContaining("paid course");
    }

    @Test
    void enroll_afterDropped_reactivatesExistingEnrollment() {
        authenticateAs(student);
        Enrollment dropped = Enrollment.builder()
                .id(55L).student(student).course(freeCourse)
                .status(EnrollmentStatus.DROPPED)
                .completedAt(LocalDateTime.now().minusDays(2))
                .build();

        when(courseRepository.findById(100L)).thenReturn(Optional.of(freeCourse));
        when(enrollmentRepository.findByStudentIdAndCourseId(10L, 100L)).thenReturn(Optional.of(dropped));
        when(enrollmentRepository.save(dropped)).thenReturn(dropped);

        EnrollmentResponse resp = enrollmentService.enroll(100L);

        assertThat(resp.getStatus()).isEqualTo(EnrollmentStatus.ACTIVE);
        assertThat(resp.getCompletedAt()).isNull();
        verify(searchService).updateStudentCount(100L, 1);
    }

    @Test
    void enroll_alreadyActive_throwsConflict() {
        authenticateAs(student);
        Enrollment active = Enrollment.builder().id(55L).student(student).course(freeCourse).status(EnrollmentStatus.ACTIVE).build();
        when(courseRepository.findById(100L)).thenReturn(Optional.of(freeCourse));
        when(enrollmentRepository.findByStudentIdAndCourseId(10L, 100L)).thenReturn(Optional.of(active));

        assertThatThrownBy(() -> enrollmentService.enroll(100L))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void dropCourse_activeEnrollment_setsDroppedAndDecrementsCount() {
        authenticateAs(student);
        Enrollment active = Enrollment.builder().id(55L).student(student).course(freeCourse).status(EnrollmentStatus.ACTIVE).build();
        when(enrollmentRepository.findByStudentIdAndCourseId(10L, 100L)).thenReturn(Optional.of(active));
        when(enrollmentRepository.save(active)).thenReturn(active);

        EnrollmentResponse resp = enrollmentService.dropCourse(100L);

        assertThat(resp.getStatus()).isEqualTo(EnrollmentStatus.DROPPED);
        verify(searchService).updateStudentCount(100L, -1);
    }

    @Test
    void dropCourse_alreadyDropped_throwsConflict() {
        authenticateAs(student);
        Enrollment dropped = Enrollment.builder().id(55L).student(student).course(freeCourse).status(EnrollmentStatus.DROPPED).build();
        when(enrollmentRepository.findByStudentIdAndCourseId(10L, 100L)).thenReturn(Optional.of(dropped));

        assertThatThrownBy(() -> enrollmentService.dropCourse(100L))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void getCourseEnrollments_byNonOwnerInstructor_throwsForbidden() {
        authenticateAs(otherInstructor);
        when(courseRepository.findById(100L)).thenReturn(Optional.of(freeCourse));

        assertThatThrownBy(() -> enrollmentService.getCourseEnrollments(100L, 0, 10))
                .isInstanceOf(ForbiddenOperationException.class);
    }

    @Test
    void getCourseEnrollments_byOwner_returnsPage() {
        authenticateAs(instructor);
        Enrollment active = Enrollment.builder().id(55L).student(student).course(freeCourse).status(EnrollmentStatus.ACTIVE).build();
        when(courseRepository.findById(100L)).thenReturn(Optional.of(freeCourse));
        when(enrollmentRepository.findByCourseId(eq(100L), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(active)));

        var page = enrollmentService.getCourseEnrollments(100L, 0, 10);

        assertThat(page.getTotalElements()).isEqualTo(1);
        assertThat(page.getContent().get(0).getStudentEmail()).isEqualTo("student@lms.com");
    }
}
