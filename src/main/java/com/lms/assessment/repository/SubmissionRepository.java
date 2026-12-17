package com.lms.assessment.repository;

import com.lms.assessment.entity.Submission;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface SubmissionRepository extends JpaRepository<Submission, Long> {

    boolean existsByStudentIdAndQuizId(Long studentId, Long quizId);

    boolean existsByQuizId(Long quizId);

    @EntityGraph(attributePaths = {"quiz", "student"})
    Optional<Submission> findByStudentIdAndQuizId(Long studentId, Long quizId);

    @EntityGraph(attributePaths = {"quiz", "student"})
    List<Submission> findByStudentIdOrderBySubmittedAtDesc(Long studentId);

    @EntityGraph(attributePaths = {"quiz", "student"})
    Page<Submission> findByQuizId(Long quizId, Pageable pageable);

    long countByStudentIdAndQuizCourseIdAndQuizPublishedTrueAndPassedTrue(Long studentId, Long courseId);
}
