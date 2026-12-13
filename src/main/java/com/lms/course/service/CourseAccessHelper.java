package com.lms.course.service;

import com.lms.course.dto.LessonResponse;
import com.lms.course.dto.ModuleResponse;
import com.lms.course.entity.Course;
import com.lms.course.entity.CourseStatus;
import com.lms.course.entity.Lesson;
import com.lms.course.entity.Module;
import com.lms.enrollment.entity.EnrollmentStatus;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.exception.ForbiddenOperationException;
import com.lms.exception.ResourceNotFoundException;
import com.lms.user.entity.Role;
import com.lms.user.entity.User;
import com.lms.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/**
 * Shared ownership, visibility, and curriculum mapping helpers for Course and Module services.
 */
@Component
@RequiredArgsConstructor
public class CourseAccessHelper {

    private final UserRepository userRepository;
    private final EnrollmentRepository enrollmentRepository;

    public Optional<User> getCurrentUserOptional() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
            return Optional.empty();
        }
        return userRepository.findByEmailIgnoreCase(auth.getName());
    }

    public User getCurrentUser() {
        return getCurrentUserOptional()
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }

    public boolean canManageCourse(Course course, User user) {
        return user.getRole() == Role.ADMIN
                || course.getInstructor().getId().equals(user.getId());
    }

    public void assertCanManageCourse(Course course, User user) {
        if (!canManageCourse(course, user)) {
            throw new ForbiddenOperationException("You do not have permission to modify this course");
        }
    }

    public boolean assertCanViewCourse(Course course) {
        Optional<User> currentUser = getCurrentUserOptional();
        boolean isManager = currentUser.map(u -> canManageCourse(course, u)).orElse(false);

        if (course.getStatus() != CourseStatus.PUBLISHED && !isManager) {
            throw new ResourceNotFoundException("Course not found");
        }

        return isManager || currentUser
                .flatMap(u -> enrollmentRepository.findByStudentIdAndCourseId(u.getId(), course.getId()))
                .map(e -> e.getStatus() != EnrollmentStatus.DROPPED)
                .orElse(false);
    }

    public ModuleResponse toModuleResponse(Module module, boolean includeAllContentUrls) {
        List<LessonResponse> lessons = module.getLessons().stream()
                .map(lesson -> toLessonResponse(lesson, includeAllContentUrls || lesson.isFree()))
                .toList();

        return ModuleResponse.builder()
                .id(module.getId())
                .courseId(module.getCourse().getId())
                .title(module.getTitle())
                .description(module.getDescription())
                .position(module.getPosition())
                .lessons(lessons)
                .build();
    }

    public LessonResponse toLessonResponse(Lesson lesson, boolean includeContentUrl) {
        return LessonResponse.builder()
                .id(lesson.getId())
                .moduleId(lesson.getModule().getId())
                .title(lesson.getTitle())
                .description(lesson.getDescription())
                .contentUrl(includeContentUrl ? lesson.getContentUrl() : null)
                .thumbnailUrl(lesson.getThumbnailUrl())
                .type(lesson.getType())
                .mediaStatus(lesson.getMediaStatus())
                .duration(lesson.getDuration())
                .position(lesson.getPosition())
                .free(lesson.isFree())
                .build();
    }
}
