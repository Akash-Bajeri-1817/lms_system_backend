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
import com.lms.review.dto.CourseRatingResponse;
import com.lms.review.dto.ReviewRequest;
import com.lms.review.dto.ReviewResponse;
import com.lms.review.entity.Review;
import com.lms.review.repository.ReviewRepository;
import com.lms.search.service.SearchService;
import com.lms.user.entity.Role;
import com.lms.user.entity.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReviewServiceTest {

    @Mock private ReviewRepository reviewRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private EnrollmentRepository enrollmentRepository;
    @Mock private CourseAccessHelper courseAccessHelper;
    @Mock private SearchService searchService;
    @Mock private AdminAuditService adminAuditService;

    @InjectMocks
    private ReviewService reviewService;

    private User student;
    private Course course;

    @BeforeEach
    void setUp() {
        student = User.builder().id(10L).email("s@lms.local").firstName("Maya").lastName("Lin").role(Role.STUDENT).build();
        course = Course.builder().id(100L).title("Elastic Java").status(CourseStatus.PUBLISHED).build();
    }

    @Test
    void createReview_enforcesEnrollmentDuplicateAndSyncsSearchSafely() {
        ReviewRequest req = new ReviewRequest();
        req.setRating(5);
        req.setComment("  Great course!  ");

        when(courseAccessHelper.getCurrentUser()).thenReturn(student);
        when(courseRepository.findById(100L)).thenReturn(Optional.of(course));
        when(enrollmentRepository.existsByStudentIdAndCourseIdAndStatusNot(10L, 100L, EnrollmentStatus.DROPPED))
                .thenReturn(false);

        assertThatThrownBy(() -> reviewService.createReview(100L, req))
                .isInstanceOf(ForbiddenOperationException.class);

        when(enrollmentRepository.existsByStudentIdAndCourseIdAndStatusNot(10L, 100L, EnrollmentStatus.DROPPED))
                .thenReturn(true);
        when(reviewRepository.existsByStudentIdAndCourseId(10L, 100L)).thenReturn(true);

        assertThatThrownBy(() -> reviewService.createReview(100L, req))
                .isInstanceOf(ConflictException.class);

        when(reviewRepository.existsByStudentIdAndCourseId(10L, 100L)).thenReturn(false);
        when(reviewRepository.save(any(Review.class))).thenAnswer(inv -> {
            Review r = inv.getArgument(0);
            r.setId(55L);
            return r;
        });
        when(reviewRepository.findAverageRatingByCourseId(100L)).thenReturn(4.666);
        doThrow(new RuntimeException("ES offline")).when(searchService).updateCourseRating(100L, 4.7);

        ReviewResponse res = reviewService.createReview(100L, req);
        assertThat(res.getId()).isEqualTo(55L);
        assertThat(res.getComment()).isEqualTo("Great course!");
        verify(searchService).updateCourseRating(100L, 4.7);
    }

    @Test
    void deleteReviewById_deletesReviewAndResyncsZeroAverageWhenLastRemoved() {
        Review existing = Review.builder().id(88L).student(student).course(course).rating(4).comment("Ok").build();
        when(reviewRepository.findWithCourseById(88L)).thenReturn(Optional.of(existing));
        when(reviewRepository.findAverageRatingByCourseId(100L)).thenReturn(null);

        reviewService.deleteReviewById(88L);

        verify(reviewRepository).delete(existing);
        verify(searchService).updateCourseRating(100L, 0.0);
    }

    @Test
    void getCourseReviews_aggregatesStarDistributionInSingleQuery() {
        Review review = Review.builder().id(1L).student(student).course(course).rating(5).comment("Awesome").build();
        when(courseRepository.findById(100L)).thenReturn(Optional.of(course));
        when(courseAccessHelper.assertCanViewCourse(course)).thenReturn(true);
        when(reviewRepository.findByCourseIdOrderByCreatedAtDesc(eq(100L), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(review)));
        when(reviewRepository.countRatingsGroupedByCourseId(100L)).thenReturn(List.of(
                new Object[]{5, 3L},
                new Object[]{3, 1L}
        ));
        when(reviewRepository.findAverageRatingByCourseId(100L)).thenReturn(4.5);

        CourseRatingResponse rating = reviewService.getCourseReviews(100L, 0, 10);
        assertThat(rating.getTotalReviews()).isEqualTo(4L);
        assertThat(rating.getFiveStars()).isEqualTo(3);
        assertThat(rating.getThreeStars()).isEqualTo(1);
        assertThat(rating.getOneStar()).isEqualTo(0);
        assertThat(rating.getAverageRating()).isEqualTo(4.5);
    }
}
