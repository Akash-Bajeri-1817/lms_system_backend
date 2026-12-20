package com.lms.enrollment.service;

import com.lms.common.PageResponse;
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
import com.lms.exception.ResourceNotFoundException;
import com.lms.notification.service.EmailService;
import com.lms.notification.service.EmailTemplateService;
import com.lms.search.service.SearchService;
import com.lms.user.entity.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Manages free course enrollments, drop/reactivation lifecycle, and instructor enrollment rosters.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EnrollmentService {

    private final EnrollmentRepository enrollmentRepository;
    private final CourseRepository courseRepository;
    private final CourseAccessHelper courseAccessHelper;
    private final EmailService emailService;
    private final EmailTemplateService templateService;
    private final SearchService searchService;

    @Transactional
    public EnrollmentResponse enroll(Long courseId) {
        User student = courseAccessHelper.getCurrentUser();
        Course course = courseRepository.findById(courseId)
                .orElseThrow(() -> new ResourceNotFoundException("Course not found"));

        if (course.getStatus() != CourseStatus.PUBLISHED) {
            throw new BusinessValidationException("Course is not available for enrollment");
        }

        if (course.getPrice().compareTo(BigDecimal.ZERO) > 0) {
            throw new BusinessValidationException(
                    "This is a paid course. Please complete payment first."
            );
        }

        Optional<Enrollment> existingOpt = enrollmentRepository.findByStudentIdAndCourseId(student.getId(), courseId);
        if (existingOpt.isPresent() && existingOpt.get().getStatus() != EnrollmentStatus.DROPPED) {
            throw new ConflictException("You are already enrolled in this course");
        }

        Enrollment saved = activateOrCreateEnrollment(student, course, existingOpt.orElse(null));

        schedulePostCommit(() -> {
            safeUpdateStudentCount(courseId, 1);
            emailService.sendEmail(
                    student.getEmail(),
                    "Enrolled: " + course.getTitle(),
                    templateService.enrollmentEmail(
                            student.getFirstName(),
                            course.getTitle(),
                            formatFullName(course.getInstructor())
                    )
            );
        });

        return mapToResponse(saved);
    }

    /**
     * Activates an enrollment (creating a new row or reactivating a DROPPED one) for verified payments.
     */
    @Transactional
    public Enrollment activatePaidEnrollment(User student, Course course) {
        Optional<Enrollment> existingOpt = enrollmentRepository.findByStudentIdAndCourseId(
                student.getId(), course.getId());
        boolean countIncrementNeeded = existingOpt.isEmpty()
                || existingOpt.get().getStatus() == EnrollmentStatus.DROPPED;

        Enrollment saved = activateOrCreateEnrollment(student, course, existingOpt.orElse(null));
        if (countIncrementNeeded) {
            schedulePostCommit(() -> safeUpdateStudentCount(course.getId(), 1));
        }
        return saved;
    }

    @Transactional(readOnly = true)
    public PageResponse<EnrollmentResponse> getMyEnrollments(int page, int size) {
        User student = courseAccessHelper.getCurrentUser();
        Pageable pageable = PageResponse.pageRequest(page, size, Sort.by("enrolledAt").descending());
        Page<EnrollmentResponse> result = enrollmentRepository
                .findByStudentId(student.getId(), pageable)
                .map(this::mapToResponse);
        return PageResponse.from(result);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> checkEnrollment(Long courseId) {
        if (!courseRepository.existsById(courseId)) {
            throw new ResourceNotFoundException("Course not found");
        }
        User user = courseAccessHelper.getCurrentUser();
        Optional<Enrollment> enrollment = enrollmentRepository.findByStudentIdAndCourseId(user.getId(), courseId);

        boolean enrolled = enrollment.map(e -> e.getStatus() != EnrollmentStatus.DROPPED).orElse(false);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("courseId", courseId);
        result.put("enrolled", enrolled);
        result.put("status", enrollment.map(Enrollment::getStatus).orElse(null));
        return result;
    }

    @Transactional(readOnly = true)
    public PageResponse<EnrollmentResponse> getCourseEnrollments(Long courseId, int page, int size) {
        User currentUser = courseAccessHelper.getCurrentUser();
        Course course = courseRepository.findById(courseId)
                .orElseThrow(() -> new ResourceNotFoundException("Course not found"));
        courseAccessHelper.assertCanManageCourse(course, currentUser);

        Pageable pageable = PageResponse.pageRequest(page, size, Sort.by("enrolledAt").descending());
        return PageResponse.from(
                enrollmentRepository.findByCourseId(courseId, pageable).map(this::mapToResponse)
        );
    }

    @Transactional
    public EnrollmentResponse dropCourse(Long courseId) {
        User student = courseAccessHelper.getCurrentUser();

        Enrollment enrollment = enrollmentRepository
                .findByStudentIdAndCourseId(student.getId(), courseId)
                .orElseThrow(() -> new ResourceNotFoundException("Enrollment not found"));

        if (enrollment.getStatus() == EnrollmentStatus.DROPPED) {
            throw new ConflictException("You have already dropped this course");
        }
        if (enrollment.getStatus() == EnrollmentStatus.COMPLETED) {
            throw new BusinessValidationException("Completed courses cannot be dropped");
        }

        enrollment.setStatus(EnrollmentStatus.DROPPED);
        Enrollment saved = enrollmentRepository.save(enrollment);

        schedulePostCommit(() -> safeUpdateStudentCount(courseId, -1));
        return mapToResponse(saved);
    }

    private Enrollment activateOrCreateEnrollment(User student, Course course, Enrollment existing) {
        if (existing != null) {
            if (existing.getStatus() == EnrollmentStatus.DROPPED) {
                existing.setStatus(EnrollmentStatus.ACTIVE);
                existing.setEnrolledAt(LocalDateTime.now());
                existing.setCompletedAt(null);
                return enrollmentRepository.save(existing);
            }
            return existing;
        }

        Enrollment enrollment = Enrollment.builder()
                .student(student)
                .course(course)
                .status(EnrollmentStatus.ACTIVE)
                .build();
        return enrollmentRepository.save(enrollment);
    }

    private EnrollmentResponse mapToResponse(Enrollment e) {
        return EnrollmentResponse.builder()
                .id(e.getId())
                .courseId(e.getCourse().getId())
                .courseTitle(e.getCourse().getTitle())
                .courseSlug(e.getCourse().getSlug())
                .courseThumbnailUrl(e.getCourse().getThumbnailUrl())
                .studentId(e.getStudent().getId())
                .studentName(formatFullName(e.getStudent()))
                .studentEmail(e.getStudent().getEmail())
                .instructorName(formatFullName(e.getCourse().getInstructor()))
                .status(e.getStatus())
                .enrolledAt(e.getEnrolledAt())
                .completedAt(e.getCompletedAt())
                .build();
    }

    private String formatFullName(User user) {
        return user.getFirstName() + " " + user.getLastName();
    }

    private void schedulePostCommit(Runnable task) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    private void safeUpdateStudentCount(Long courseId, int delta) {
        try {
            searchService.updateStudentCount(courseId, delta);
        } catch (Exception ex) {
            log.warn("Failed to update Elasticsearch student count for course {}: {}", courseId, ex.getMessage());
        }
    }
}
