package com.lms.course.service;

import com.lms.common.PageResponse;
import com.lms.course.dto.CourseDetailResponse;
import com.lms.course.dto.CourseRequest;
import com.lms.course.dto.CourseResponse;
import com.lms.course.dto.ModuleResponse;
import com.lms.course.entity.Course;
import com.lms.course.entity.CourseStatus;
import com.lms.course.repository.CourseRepository;
import com.lms.course.repository.ModuleRepository;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.exception.ConflictException;
import com.lms.exception.ResourceNotFoundException;
import com.lms.payment.repository.PaymentRepository;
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

import java.util.List;
import java.util.Locale;

/**
 * Manages course lifecycle, ownership authorization, visibility, and post-commit Elasticsearch sync.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CourseService {

    private final CourseRepository courseRepository;
    private final ModuleRepository moduleRepository;
    private final EnrollmentRepository enrollmentRepository;
    private final PaymentRepository paymentRepository;
    private final SearchService searchService;
    private final CourseAccessHelper accessHelper;

    @Transactional
    public CourseResponse createCourse(CourseRequest request) {
        User instructor = accessHelper.getCurrentUser();
        String trimmedTitle = request.getTitle().trim();

        Course course = Course.builder()
                .title(trimmedTitle)
                .description(trimOrNull(request.getDescription()))
                .slug(generateSlug(trimmedTitle))
                .status(CourseStatus.DRAFT)
                .price(request.getPrice())
                .instructor(instructor)
                .build();

        return mapToResponse(courseRepository.save(course));
    }

    @Transactional
    public CourseResponse updateCourse(Long id, CourseRequest request) {
        User currentUser = accessHelper.getCurrentUser();
        Course course = findCourseOrThrow(id);
        accessHelper.assertCanManageCourse(course, currentUser);

        course.setTitle(request.getTitle().trim());
        course.setDescription(trimOrNull(request.getDescription()));
        course.setPrice(request.getPrice());

        Course saved = courseRepository.save(course);
        if (saved.getStatus() == CourseStatus.PUBLISHED) {
            schedulePostCommit(() -> safeIndexCourse(saved));
        }

        return mapToResponse(saved);
    }

    @Transactional
    public CourseResponse publishCourse(Long id) {
        User currentUser = accessHelper.getCurrentUser();
        Course course = findCourseOrThrow(id);
        accessHelper.assertCanManageCourse(course, currentUser);

        course.setStatus(CourseStatus.PUBLISHED);
        Course saved = courseRepository.save(course);
        schedulePostCommit(() -> safeIndexCourse(saved));

        return mapToResponse(saved);
    }

    @Transactional
    public CourseResponse archiveCourse(Long id) {
        User currentUser = accessHelper.getCurrentUser();
        Course course = findCourseOrThrow(id);
        accessHelper.assertCanManageCourse(course, currentUser);

        course.setStatus(CourseStatus.ARCHIVED);
        Course saved = courseRepository.save(course);
        schedulePostCommit(() -> safeRemoveCourse(saved.getId()));

        return mapToResponse(saved);
    }

    @Transactional
    public void deleteCourse(Long id) {
        User currentUser = accessHelper.getCurrentUser();
        Course course = findCourseOrThrow(id);
        accessHelper.assertCanManageCourse(course, currentUser);

        if (enrollmentRepository.existsByCourseId(id) || paymentRepository.existsByCourseId(id)) {
            throw new ConflictException(
                    "Cannot delete a course with existing enrollments or payments; archive it instead"
            );
        }

        courseRepository.delete(course);
        schedulePostCommit(() -> safeRemoveCourse(id));
    }

    @Transactional(readOnly = true)
    public PageResponse<CourseResponse> getPublishedCourses(int page, int size) {
        Pageable pageable = PageRequest.of(page, size, Sort.by("createdAt").descending());
        Page<CourseResponse> result = courseRepository
                .findByStatus(CourseStatus.PUBLISHED, pageable)
                .map(this::mapToResponse);
        return PageResponse.from(result);
    }

    @Transactional(readOnly = true)
    public PageResponse<CourseResponse> getAllCourses(int page, int size) {
        Pageable pageable = PageRequest.of(page, size, Sort.by("createdAt").descending());
        Page<CourseResponse> result = courseRepository.findAll(pageable)
                .map(this::mapToResponse);
        return PageResponse.from(result);
    }

    @Transactional(readOnly = true)
    public PageResponse<CourseResponse> getMyCourses(CourseStatus status, int page, int size) {
        User currentUser = accessHelper.getCurrentUser();
        Pageable pageable = PageRequest.of(page, size, Sort.by("createdAt").descending());

        Page<Course> coursePage = status != null
                ? courseRepository.findByInstructorIdAndStatus(currentUser.getId(), status, pageable)
                : courseRepository.findByInstructorId(currentUser.getId(), pageable);

        return PageResponse.from(coursePage.map(this::mapToResponse));
    }

    @Transactional(readOnly = true)
    public CourseDetailResponse getCourseById(Long id) {
        Course course = findCourseOrThrow(id);
        return buildCourseDetail(course);
    }

    @Transactional(readOnly = true)
    public CourseDetailResponse getCourseBySlug(String slug) {
        Course course = courseRepository.findBySlug(slug)
                .orElseThrow(() -> new ResourceNotFoundException("Course not found"));
        return buildCourseDetail(course);
    }

    private CourseDetailResponse buildCourseDetail(Course course) {
        boolean includeAllContentUrls = accessHelper.assertCanViewCourse(course);

        List<ModuleResponse> modules = moduleRepository.findByCourseIdOrderByPositionAsc(course.getId())
                .stream()
                .map(module -> accessHelper.toModuleResponse(module, includeAllContentUrls))
                .toList();

        int totalLessons = modules.stream()
                .mapToInt(m -> m.getLessons() != null ? m.getLessons().size() : 0)
                .sum();

        return CourseDetailResponse.builder()
                .id(course.getId())
                .title(course.getTitle())
                .description(course.getDescription())
                .slug(course.getSlug())
                .status(course.getStatus())
                .price(course.getPrice())
                .thumbnailUrl(course.getThumbnailUrl())
                .instructorId(course.getInstructor().getId())
                .instructorName(formatInstructorName(course.getInstructor()))
                .totalModules(modules.size())
                .totalLessons(totalLessons)
                .modules(modules)
                .createdAt(course.getCreatedAt())
                .updatedAt(course.getUpdatedAt())
                .build();
    }

    private Course findCourseOrThrow(Long id) {
        return courseRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Course not found"));
    }

    private String generateSlug(String title) {
        String baseSlug = title.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9\\s]", "")
                .trim()
                .replaceAll("\\s+", "-");
        if (baseSlug.isBlank()) {
            baseSlug = "course";
        }

        String slug = baseSlug;
        int counter = 1;
        while (courseRepository.existsBySlug(slug)) {
            slug = baseSlug + "-" + counter++;
        }
        return slug;
    }

    private CourseResponse mapToResponse(Course course) {
        return CourseResponse.builder()
                .id(course.getId())
                .title(course.getTitle())
                .description(course.getDescription())
                .slug(course.getSlug())
                .status(course.getStatus())
                .price(course.getPrice())
                .thumbnailUrl(course.getThumbnailUrl())
                .instructorId(course.getInstructor().getId())
                .instructorName(formatInstructorName(course.getInstructor()))
                .createdAt(course.getCreatedAt())
                .updatedAt(course.getUpdatedAt())
                .build();
    }

    private String formatInstructorName(User instructor) {
        return instructor.getFirstName() + " " + instructor.getLastName();
    }

    private String trimOrNull(String value) {
        return value == null ? null : value.trim();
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

    private void safeIndexCourse(Course course) {
        try {
            searchService.indexCourse(course);
        } catch (Exception ex) {
            log.warn("Elasticsearch indexing failed for course {}: {}", course.getId(), ex.getMessage());
        }
    }

    private void safeRemoveCourse(Long courseId) {
        try {
            searchService.removeCourse(courseId);
        } catch (Exception ex) {
            log.warn("Elasticsearch removal failed for course {}: {}", courseId, ex.getMessage());
        }
    }
}
