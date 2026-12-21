package com.lms.course.service;

import com.lms.course.dto.CourseDetailResponse;
import com.lms.course.dto.CourseRequest;
import com.lms.course.dto.CourseResponse;
import com.lms.course.entity.Course;
import com.lms.course.entity.CourseStatus;
import com.lms.course.repository.CourseRepository;
import com.lms.course.repository.ModuleRepository;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.exception.ConflictException;
import com.lms.exception.ForbiddenOperationException;
import com.lms.exception.ResourceNotFoundException;
import com.lms.payment.repository.PaymentRepository;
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CourseServiceTest {

    @Mock private CourseRepository courseRepository;
    @Mock private ModuleRepository moduleRepository;
    @Mock private EnrollmentRepository enrollmentRepository;
    @Mock private PaymentRepository paymentRepository;
    @Mock private SearchService searchService;
    @Mock private UserRepository userRepository;

    private CourseService courseService;
    private User owner;
    private User otherInstructor;
    private User admin;
    private Course draftCourse;

    @BeforeEach
    void setUp() {
        CourseAccessHelper accessHelper = new CourseAccessHelper(
                new com.lms.user.service.CurrentUserService(userRepository), enrollmentRepository);
        courseService = new CourseService(
                courseRepository,
                moduleRepository,
                enrollmentRepository,
                paymentRepository,
                searchService,
                accessHelper
        );

        owner = User.builder().id(1L).email("owner@lms.com").firstName("Alice").lastName("Dev").role(Role.INSTRUCTOR).enabled(true).build();
        otherInstructor = User.builder().id(2L).email("other@lms.com").firstName("Bob").lastName("Dev").role(Role.INSTRUCTOR).enabled(true).build();
        admin = User.builder().id(3L).email("admin@lms.com").firstName("Super").lastName("Admin").role(Role.ADMIN).enabled(true).build();

        draftCourse = Course.builder()
                .id(10L)
                .title("Java 21 Deep Dive")
                .description("Master Java 21")
                .slug("java-21-deep-dive")
                .status(CourseStatus.DRAFT)
                .price(BigDecimal.valueOf(499))
                .instructor(owner)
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
    void createCourse_generatesUniqueSlugAndTrimsFields() {
        authenticateAs(owner);
        CourseRequest req = new CourseRequest();
        req.setTitle("  Java 21 Deep Dive  ");
        req.setDescription("  Learn modern Java  ");
        req.setPrice(BigDecimal.ZERO);

        when(courseRepository.existsBySlug("java-21-deep-dive")).thenReturn(true);
        when(courseRepository.existsBySlug("java-21-deep-dive-1")).thenReturn(false);
        when(courseRepository.save(any(Course.class))).thenAnswer(inv -> {
            Course c = inv.getArgument(0);
            c.setId(10L);
            return c;
        });

        CourseResponse resp = courseService.createCourse(req);

        assertThat(resp.getTitle()).isEqualTo("Java 21 Deep Dive");
        assertThat(resp.getDescription()).isEqualTo("Learn modern Java");
        assertThat(resp.getSlug()).isEqualTo("java-21-deep-dive-1");
        assertThat(resp.getStatus()).isEqualTo(CourseStatus.DRAFT);
        assertThat(resp.getInstructorId()).isEqualTo(1L);
    }

    @Test
    void updateCourse_byNonOwnerInstructor_throwsForbidden() {
        authenticateAs(otherInstructor);
        when(courseRepository.findById(10L)).thenReturn(Optional.of(draftCourse));

        CourseRequest req = new CourseRequest();
        req.setTitle("Hijacked");
        req.setPrice(BigDecimal.ONE);

        assertThatThrownBy(() -> courseService.updateCourse(10L, req))
                .isInstanceOf(ForbiddenOperationException.class);
        verify(courseRepository, never()).save(any());
    }

    @Test
    void publishCourse_byOwner_setsPublishedAndIgnoresElasticsearchFailure() {
        authenticateAs(owner);
        when(courseRepository.findById(10L)).thenReturn(Optional.of(draftCourse));
        when(courseRepository.save(draftCourse)).thenReturn(draftCourse);
        doThrow(new RuntimeException("ES down")).when(searchService).indexCourse(draftCourse);

        CourseResponse resp = courseService.publishCourse(10L);

        assertThat(resp.getStatus()).isEqualTo(CourseStatus.PUBLISHED);
        verify(searchService).indexCourse(draftCourse);
    }

    @Test
    void archiveCourse_byAdmin_setsArchivedAndRemovesFromSearch() {
        authenticateAs(admin);
        draftCourse.setStatus(CourseStatus.PUBLISHED);
        when(courseRepository.findById(10L)).thenReturn(Optional.of(draftCourse));
        when(courseRepository.save(draftCourse)).thenReturn(draftCourse);

        CourseResponse resp = courseService.archiveCourse(10L);

        assertThat(resp.getStatus()).isEqualTo(CourseStatus.ARCHIVED);
        verify(searchService).removeCourse(10L);
    }

    @Test
    void deleteCourse_withExistingEnrollments_throwsConflict() {
        authenticateAs(owner);
        when(courseRepository.findById(10L)).thenReturn(Optional.of(draftCourse));
        when(enrollmentRepository.existsByCourseId(10L)).thenReturn(true);

        assertThatThrownBy(() -> courseService.deleteCourse(10L))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("archive it instead");
        verify(courseRepository, never()).delete(any());
    }

    @Test
    void deleteCourse_withExistingPayments_throwsConflict() {
        authenticateAs(owner);
        when(courseRepository.findById(10L)).thenReturn(Optional.of(draftCourse));
        when(enrollmentRepository.existsByCourseId(10L)).thenReturn(false);
        when(paymentRepository.existsByCourseId(10L)).thenReturn(true);

        assertThatThrownBy(() -> courseService.deleteCourse(10L))
                .isInstanceOf(ConflictException.class);
        verify(courseRepository, never()).delete(any());
    }

    @Test
    void deleteCourse_unused_deletesAndRemovesFromSearch() {
        authenticateAs(owner);
        when(courseRepository.findById(10L)).thenReturn(Optional.of(draftCourse));
        when(enrollmentRepository.existsByCourseId(10L)).thenReturn(false);
        when(paymentRepository.existsByCourseId(10L)).thenReturn(false);

        courseService.deleteCourse(10L);

        verify(courseRepository).delete(draftCourse);
        verify(searchService).removeCourse(10L);
    }

    @Test
    void getCourseById_draftHiddenFromAnonymousUser() {
        when(courseRepository.findById(10L)).thenReturn(Optional.of(draftCourse));

        assertThatThrownBy(() -> courseService.getCourseById(10L))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getCourseBySlug_draftVisibleToOwner() {
        authenticateAs(owner);
        when(courseRepository.findBySlug("java-21-deep-dive")).thenReturn(Optional.of(draftCourse));
        when(moduleRepository.findByCourseIdOrderByPositionAsc(10L)).thenReturn(List.of());

        CourseDetailResponse detail = courseService.getCourseBySlug("java-21-deep-dive");

        assertThat(detail.getId()).isEqualTo(10L);
        assertThat(detail.getTotalModules()).isZero();
    }
}
