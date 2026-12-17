package com.lms.progress.repository;

import com.lms.progress.entity.Certificate;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface CertificateRepository extends JpaRepository<Certificate, Long> {

    boolean existsByStudentIdAndCourseId(Long studentId, Long courseId);

    @EntityGraph(attributePaths = {"student", "course"})
    Optional<Certificate> findByStudentIdAndCourseId(Long studentId, Long courseId);

    @EntityGraph(attributePaths = {"student", "course"})
    List<Certificate> findByStudentIdOrderByIssuedAtDesc(Long studentId);

    @EntityGraph(attributePaths = {"student", "course"})
    List<Certificate> findByStudentId(Long studentId);

    @EntityGraph(attributePaths = {"student", "course"})
    Optional<Certificate> findByCertificateNumber(String certificateNumber);
}
