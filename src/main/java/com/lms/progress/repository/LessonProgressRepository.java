package com.lms.progress.repository;

import com.lms.progress.entity.LessonProgress;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface LessonProgressRepository extends JpaRepository<LessonProgress, Long> {

    @EntityGraph(attributePaths = {"lesson", "course"})
    Optional<LessonProgress> findByStudentIdAndLessonId(Long studentId, Long lessonId);

    @EntityGraph(attributePaths = {"lesson", "course"})
    List<LessonProgress> findByStudentIdAndCourseId(Long studentId, Long courseId);

    long countByStudentIdAndCourseIdAndCompleted(Long studentId, Long courseId, boolean completed);
}
