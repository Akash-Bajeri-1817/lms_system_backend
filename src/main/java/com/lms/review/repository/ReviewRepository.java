package com.lms.review.repository;

import com.lms.review.entity.Review;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface ReviewRepository extends JpaRepository<Review, Long> {

    @EntityGraph(attributePaths = {"student", "course"})
    Optional<Review> findWithCourseById(Long id);

    boolean existsByStudentIdAndCourseId(Long studentId, Long courseId);

    @EntityGraph(attributePaths = {"student", "course"})
    Optional<Review> findByStudentIdAndCourseId(Long studentId, Long courseId);

    @EntityGraph(attributePaths = {"student"})
    Page<Review> findByCourseIdOrderByCreatedAtDesc(Long courseId, Pageable pageable);

    @Query("SELECT AVG(r.rating) FROM Review r WHERE r.course.id = :courseId")
    Double findAverageRatingByCourseId(@Param("courseId") Long courseId);

    @Query("SELECT r.rating, COUNT(r) FROM Review r WHERE r.course.id = :courseId GROUP BY r.rating")
    List<Object[]> countRatingsGroupedByCourseId(@Param("courseId") Long courseId);

    @Query("SELECT r.course.id, AVG(r.rating) FROM Review r GROUP BY r.course.id")
    List<Object[]> findAverageRatingsGroupedByCourse();

    long countByCourseId(Long courseId);

    long countByCourseIdAndRating(Long courseId, Integer rating);
}
