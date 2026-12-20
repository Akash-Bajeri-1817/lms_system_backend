package com.lms.review.service;

import com.lms.admin.service.AdminAuditService;
import com.lms.course.entity.Course;
import com.lms.course.entity.CourseStatus;
import com.lms.course.repository.CourseRepository;
import com.lms.course.service.CourseAccessHelper;
import com.lms.enrollment.entity.EnrollmentStatus;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.exception.ConflictException;
import com.lms.exception.ForbiddenOperationException;
import com.lms.exception.ResourceNotFoundException;
import com.lms.review.dto.CourseRatingResponse;
import com.lms.review.dto.ReviewRequest;
import com.lms.review.dto.ReviewResponse;
import com.lms.review.entity.Review;
import com.lms.review.repository.ReviewRepository;
import com.lms.search.service.SearchService;
import com.lms.user.entity.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Manages enrollment-gated course reviews, admin moderation, rating breakdowns, and post-commit ES sync.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReviewService {

    private static final int MAX_PAGE_SIZE = 50;

    private final ReviewRepository reviewRepository;
    private final CourseRepository courseRepository;
    private final EnrollmentRepository enrollmentRepository;
    private final CourseAccessHelper courseAccessHelper;
    private final SearchService searchService;
    private final AdminAuditService adminAuditService;

    @Transactional
    public ReviewResponse createReview(Long courseId, ReviewRequest request) {
        User student = courseAccessHelper.getCurrentUser();
        Course course = courseRepository.findById(courseId)
                .orElseThrow(() -> new ResourceNotFoundException("Course not found"));

        if (course.getStatus() != CourseStatus.PUBLISHED) {
            throw new ResourceNotFoundException("Course not found");
        }

        boolean activelyEnrolled = enrollmentRepository.existsByStudentIdAndCourseIdAndStatusNot(
                student.getId(), courseId, EnrollmentStatus.DROPPED);
        if (!activelyEnrolled) {
            throw new ForbiddenOperationException("You must have an active enrollment to review this course");
        }

        if (reviewRepository.existsByStudentIdAndCourseId(student.getId(), courseId)) {
            throw new ConflictException("You have already reviewed this course");
        }

        Review review = Review.builder()
                .student(student)
                .course(course)
                .rating(request.getRating())
                .comment(normalizeComment(request.getComment()))
                .build();

        Review saved = reviewRepository.save(review);
        schedulePostCommit(() -> safeSyncCourseRating(courseId));
        return mapToResponse(saved);
    }

    @Transactional
    public ReviewResponse updateReview(Long courseId, ReviewRequest request) {
        User student = courseAccessHelper.getCurrentUser();
        Review review = reviewRepository.findByStudentIdAndCourseId(student.getId(), courseId)
                .orElseThrow(() -> new ResourceNotFoundException("Review not found"));

        review.setRating(request.getRating());
        review.setComment(normalizeComment(request.getComment()));

        Review saved = reviewRepository.save(review);
        schedulePostCommit(() -> safeSyncCourseRating(courseId));
        return mapToResponse(saved);
    }

    @Transactional
    public void deleteReview(Long courseId) {
        User student = courseAccessHelper.getCurrentUser();
        Review review = reviewRepository.findByStudentIdAndCourseId(student.getId(), courseId)
                .orElseThrow(() -> new ResourceNotFoundException("Review not found"));

        reviewRepository.delete(review);
        schedulePostCommit(() -> safeSyncCourseRating(courseId));
    }

    @Transactional
    public void deleteReviewById(Long reviewId) {
        Review review = reviewRepository.findWithCourseById(reviewId)
                .orElseThrow(() -> new ResourceNotFoundException("Review not found"));
        Long courseId = review.getCourse().getId();

        reviewRepository.delete(review);
        adminAuditService.record(
                courseAccessHelper.getCurrentUser(),
                "REVIEW_DELETED_BY_ADMIN",
                "REVIEW",
                reviewId,
                "Deleted review on courseId=" + courseId
        );
        schedulePostCommit(() -> safeSyncCourseRating(courseId));
        log.info("Review {} deleted by admin moderation for course {}", reviewId, courseId);
    }

    @Transactional(readOnly = true)
    public CourseRatingResponse getCourseReviews(Long courseId, int page, int size) {
        Course course = courseRepository.findById(courseId)
                .orElseThrow(() -> new ResourceNotFoundException("Course not found"));
        courseAccessHelper.assertCanViewCourse(course);

        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);

        Page<Review> reviewPage = reviewRepository.findByCourseIdOrderByCreatedAtDesc(
                courseId, PageRequest.of(safePage, safeSize));

        Map<Integer, Integer> countsByStar = new HashMap<>();
        for (Object[] row : reviewRepository.countRatingsGroupedByCourseId(courseId)) {
            int star = ((Number) row[0]).intValue();
            int count = ((Number) row[1]).intValue();
            countsByStar.put(star, count);
        }

        long totalReviews = countsByStar.values().stream().mapToLong(Integer::longValue).sum();
        Double average = totalReviews > 0 ? reviewRepository.findAverageRatingByCourseId(courseId) : 0.0;

        List<ReviewResponse> reviews = reviewPage.getContent()
                .stream()
                .map(this::mapToResponse)
                .toList();

        return CourseRatingResponse.builder()
                .courseId(courseId)
                .courseTitle(course.getTitle())
                .averageRating(roundAverage(average))
                .totalReviews(totalReviews)
                .fiveStars(countsByStar.getOrDefault(5, 0))
                .fourStars(countsByStar.getOrDefault(4, 0))
                .threeStars(countsByStar.getOrDefault(3, 0))
                .twoStars(countsByStar.getOrDefault(2, 0))
                .oneStar(countsByStar.getOrDefault(1, 0))
                .reviews(reviews)
                .build();
    }

    private void safeSyncCourseRating(Long courseId) {
        try {
            Double newAverage = reviewRepository.findAverageRatingByCourseId(courseId);
            searchService.updateCourseRating(courseId, roundAverage(newAverage));
        } catch (Exception ex) {
            log.warn("Failed to sync course {} rating to Elasticsearch: {}", courseId, ex.getMessage());
        }
    }

    private double roundAverage(Double value) {
        return value == null ? 0.0 : Math.round(value * 10.0) / 10.0;
    }

    private String normalizeComment(String comment) {
        return comment == null ? null : comment.trim();
    }

    private ReviewResponse mapToResponse(Review r) {
        User student = r.getStudent();
        return ReviewResponse.builder()
                .id(r.getId())
                .courseId(r.getCourse().getId())
                .studentId(student.getId())
                .studentName((student.getFirstName() + " " + student.getLastName()).trim())
                .rating(r.getRating())
                .comment(r.getComment())
                .createdAt(r.getCreatedAt())
                .updatedAt(r.getUpdatedAt())
                .build();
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
}
