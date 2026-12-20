package com.lms.instructor.repository;

import com.lms.instructor.entity.ApplicationStatus;
import com.lms.instructor.entity.InstructorApplication;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface InstructorApplicationRepository
        extends JpaRepository<InstructorApplication, Long> {

    boolean existsByApplicantIdAndStatus(Long userId, ApplicationStatus status);

    List<InstructorApplication> findByStatus(ApplicationStatus status);

    @EntityGraph(attributePaths = {"applicant", "reviewedBy"})
    Page<InstructorApplication> findByStatus(ApplicationStatus status, Pageable pageable);

    @Override
    @EntityGraph(attributePaths = {"applicant", "reviewedBy"})
    Page<InstructorApplication> findAll(Pageable pageable);

    @EntityGraph(attributePaths = {"applicant", "reviewedBy"})
    Optional<InstructorApplication> findByApplicantId(Long userId);

    long countByStatus(ApplicationStatus status);
}
