package com.lms.enrollment.repository;

import com.lms.enrollment.entity.Enrollment;
import com.lms.enrollment.entity.EnrollmentStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface EnrollmentRepository extends JpaRepository<Enrollment, Long> {

    @EntityGraph(attributePaths = {"course", "course.instructor", "student"})
    List<Enrollment> findByStudentId(Long studentId);

    @EntityGraph(attributePaths = {"course", "course.instructor", "student"})
    Page<Enrollment> findByStudentId(Long studentId, Pageable pageable);

    @EntityGraph(attributePaths = {"course", "course.instructor", "student"})
    List<Enrollment> findByCourseId(Long courseId);

    @EntityGraph(attributePaths = {"course", "course.instructor", "student"})
    Page<Enrollment> findByCourseId(Long courseId, Pageable pageable);

    boolean existsByStudentIdAndCourseId(Long studentId, Long courseId);

    boolean existsByStudentIdAndCourseIdAndStatusNot(Long studentId, Long courseId, EnrollmentStatus status);

    @EntityGraph(attributePaths = {"course", "course.instructor", "student"})
    Optional<Enrollment> findByStudentIdAndCourseId(Long studentId, Long courseId);

    long countByCourseIdAndStatus(Long courseId, EnrollmentStatus status);

    long countByCourseIdAndStatusNot(Long courseId, EnrollmentStatus status);

    long countByStatus(EnrollmentStatus status);

    long countByStatusNot(EnrollmentStatus status);

    boolean existsByCourseId(Long courseId);
}
