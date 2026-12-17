package com.lms.assessment.repository;

import com.lms.assessment.entity.Quiz;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface QuizRepository extends JpaRepository<Quiz, Long> {

    @EntityGraph(attributePaths = {"course", "course.instructor"})
    Optional<Quiz> findWithCourseById(Long id);

    @EntityGraph(attributePaths = {"course"})
    List<Quiz> findByCourseIdOrderByCreatedAtDesc(Long courseId);

    @EntityGraph(attributePaths = {"course"})
    List<Quiz> findByCourseIdAndPublishedTrueOrderByCreatedAtDesc(Long courseId);

    long countByCourseIdAndPublishedTrue(Long courseId);
}
