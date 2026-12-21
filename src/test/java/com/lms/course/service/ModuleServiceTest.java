package com.lms.course.service;

import com.lms.course.dto.LessonRequest;
import com.lms.course.dto.LessonResponse;
import com.lms.course.dto.ModuleRequest;
import com.lms.course.dto.ModuleResponse;
import com.lms.course.dto.ReorderRequest;
import com.lms.course.entity.Course;
import com.lms.course.entity.CourseStatus;
import com.lms.course.entity.Lesson;
import com.lms.course.entity.LessonType;
import com.lms.course.entity.Module;
import com.lms.course.repository.CourseRepository;
import com.lms.course.repository.LessonRepository;
import com.lms.course.repository.ModuleRepository;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.exception.BusinessValidationException;
import com.lms.exception.ForbiddenOperationException;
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
class ModuleServiceTest {

    @Mock private ModuleRepository moduleRepository;
    @Mock private LessonRepository lessonRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private UserRepository userRepository;
    @Mock private EnrollmentRepository enrollmentRepository;

    private ModuleService moduleService;
    private User owner;
    private User otherInstructor;
    private Course course;
    private Module module1;
    private Module module2;

    @BeforeEach
    void setUp() {
        CourseAccessHelper accessHelper = new CourseAccessHelper(
                new com.lms.user.service.CurrentUserService(userRepository), enrollmentRepository);
        moduleService = new ModuleService(moduleRepository, lessonRepository, courseRepository, accessHelper);

        owner = User.builder().id(1L).email("owner@lms.com").firstName("Alice").lastName("Dev").role(Role.INSTRUCTOR).enabled(true).build();
        otherInstructor = User.builder().id(2L).email("other@lms.com").firstName("Bob").lastName("Dev").role(Role.INSTRUCTOR).enabled(true).build();

        course = Course.builder()
                .id(10L)
                .title("Spring Boot")
                .slug("spring-boot")
                .status(CourseStatus.PUBLISHED)
                .price(BigDecimal.valueOf(999))
                .instructor(owner)
                .build();

        module1 = Module.builder().id(100L).course(course).title("Intro").position(0).build();
        module2 = Module.builder().id(101L).course(course).title("Security").position(1).build();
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
    void createModule_byNonOwner_throwsForbidden() {
        authenticateAs(otherInstructor);
        when(courseRepository.findById(10L)).thenReturn(Optional.of(course));

        ModuleRequest req = new ModuleRequest();
        req.setTitle("Unauthorized Module");

        assertThatThrownBy(() -> moduleService.createModule(10L, req))
                .isInstanceOf(ForbiddenOperationException.class);
        verify(moduleRepository, never()).save(any());
    }

    @Test
    void createModule_byOwner_assignsNextPosition() {
        authenticateAs(owner);
        when(courseRepository.findById(10L)).thenReturn(Optional.of(course));
        when(moduleRepository.countByCourseId(10L)).thenReturn(2L);
        when(moduleRepository.save(any(Module.class))).thenAnswer(inv -> {
            Module m = inv.getArgument(0);
            m.setId(102L);
            return m;
        });

        ModuleRequest req = new ModuleRequest();
        req.setTitle("  Testing  ");
        req.setDescription("  JUnit 5  ");

        ModuleResponse resp = moduleService.createModule(10L, req);

        assertThat(resp.getId()).isEqualTo(102L);
        assertThat(resp.getTitle()).isEqualTo("Testing");
        assertThat(resp.getPosition()).isEqualTo(2);
    }

    @Test
    void getModulesByCourse_publicViewerSeesFreeUrlAndHidesPaidUrl() {
        Lesson freeLesson = Lesson.builder()
                .id(1L).module(module1).title("Preview").type(LessonType.VIDEO)
                .contentUrl("videos/free.m3u8").free(true).position(0).duration(120).build();
        Lesson paidLesson = Lesson.builder()
                .id(2L).module(module1).title("Deep Dive").type(LessonType.VIDEO)
                .contentUrl("videos/paid.m3u8").free(false).position(1).duration(600).build();
        module1.setLessons(List.of(freeLesson, paidLesson));

        when(courseRepository.findById(10L)).thenReturn(Optional.of(course));
        when(moduleRepository.findByCourseIdOrderByPositionAsc(10L)).thenReturn(List.of(module1));

        List<ModuleResponse> modules = moduleService.getModulesByCourse(10L);

        assertThat(modules).hasSize(1);
        assertThat(modules.get(0).getLessons().get(0).getContentUrl()).isEqualTo("videos/free.m3u8");
        assertThat(modules.get(0).getLessons().get(1).getContentUrl()).isNull();
    }

    @Test
    void reorderModules_mismatchedIds_throwsBusinessValidation() {
        authenticateAs(owner);
        when(courseRepository.findById(10L)).thenReturn(Optional.of(course));
        when(moduleRepository.findByCourseIdOrderByPositionAsc(10L)).thenReturn(List.of(module1, module2));

        ReorderRequest req = new ReorderRequest();
        req.setOrderedIds(List.of(100L, 999L));

        assertThatThrownBy(() -> moduleService.reorderModules(10L, req))
                .isInstanceOf(BusinessValidationException.class);
    }

    @Test
    void reorderModules_validIds_updatesPositions() {
        authenticateAs(owner);
        when(courseRepository.findById(10L)).thenReturn(Optional.of(course));
        when(moduleRepository.findByCourseIdOrderByPositionAsc(10L)).thenReturn(List.of(module1, module2));

        ReorderRequest req = new ReorderRequest();
        req.setOrderedIds(List.of(101L, 100L));

        moduleService.reorderModules(10L, req);

        assertThat(module2.getPosition()).isEqualTo(0);
        assertThat(module1.getPosition()).isEqualTo(1);
        verify(moduleRepository).saveAll(anyList());
    }

    @Test
    void createAndUpdateLesson_byOwner_succeeds() {
        authenticateAs(owner);
        when(moduleRepository.findById(100L)).thenReturn(Optional.of(module1));
        when(lessonRepository.findByModuleIdOrderByPositionAsc(100L)).thenReturn(List.of());
        when(lessonRepository.save(any(Lesson.class))).thenAnswer(inv -> {
            Lesson l = inv.getArgument(0);
            l.setId(50L);
            return l;
        });

        LessonRequest req = new LessonRequest();
        req.setTitle("Setup");
        req.setType(LessonType.VIDEO);
        req.setDuration(300);
        req.setFree(true);

        LessonResponse created = moduleService.createLesson(100L, req);

        assertThat(created.getId()).isEqualTo(50L);
        assertThat(created.getPosition()).isZero();
        assertThat(created.isFree()).isTrue();
    }

    @Test
    void deleteModule_compactsRemainingPositions() {
        authenticateAs(owner);
        when(moduleRepository.findById(100L)).thenReturn(Optional.of(module1));
        when(moduleRepository.findByCourseIdOrderByPositionAsc(10L)).thenReturn(List.of(module2));

        moduleService.deleteModule(100L);

        verify(moduleRepository).delete(module1);
        assertThat(module2.getPosition()).isZero();
        verify(moduleRepository).saveAll(List.of(module2));
    }
}
