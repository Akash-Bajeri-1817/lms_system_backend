package com.lms.instructor.service;

import com.lms.admin.service.AdminAuditService;
import com.lms.common.PageResponse;
import com.lms.exception.BusinessValidationException;
import com.lms.exception.ConflictException;
import com.lms.exception.ResourceNotFoundException;
import com.lms.instructor.dto.ApplicationRequest;
import com.lms.instructor.dto.ApplicationResponse;
import com.lms.instructor.dto.ReviewRequest;
import com.lms.instructor.entity.ApplicationStatus;
import com.lms.instructor.entity.InstructorApplication;
import com.lms.instructor.repository.InstructorApplicationRepository;
import com.lms.notification.service.EmailService;
import com.lms.notification.service.EmailTemplateService;
import com.lms.user.entity.Role;
import com.lms.user.entity.User;
import com.lms.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;

/**
 * Manages instructor application submissions, re-applications after rejection, and admin reviews.
 */
@Service
@RequiredArgsConstructor
public class InstructorApplicationService {

    private final InstructorApplicationRepository applicationRepository;
    private final UserRepository userRepository;
    private final EmailService emailService;
    private final EmailTemplateService templateService;
    private final AdminAuditService adminAuditService;

    @Transactional
    public ApplicationResponse apply(ApplicationRequest request) {
        User applicant = getCurrentUser();

        if (applicant.getRole() != Role.STUDENT) {
            throw new ConflictException("Only students can apply to become an instructor");
        }

        InstructorApplication existing = applicationRepository.findByApplicantId(applicant.getId())
                .orElse(null);

        InstructorApplication application;
        if (existing != null) {
            if (existing.getStatus() == ApplicationStatus.PENDING) {
                throw new ConflictException("You already have a pending application under review");
            }
            if (existing.getStatus() == ApplicationStatus.APPROVED) {
                throw new ConflictException("Your instructor application has already been approved");
            }
            // Allow re-applying after rejection by resetting the single per-user application row.
            existing.setExpertise(request.getExpertise().trim());
            existing.setExperience(request.getExperience().trim());
            existing.setReason(request.getReason().trim());
            existing.setStatus(ApplicationStatus.PENDING);
            existing.setRejectionReason(null);
            existing.setReviewedAt(null);
            existing.setReviewedBy(null);
            existing.setAppliedAt(LocalDateTime.now());
            application = existing;
        } else {
            application = InstructorApplication.builder()
                    .applicant(applicant)
                    .expertise(request.getExpertise().trim())
                    .experience(request.getExperience().trim())
                    .reason(request.getReason().trim())
                    .status(ApplicationStatus.PENDING)
                    .build();
        }

        return mapToResponse(applicationRepository.save(application));
    }

    @Transactional(readOnly = true)
    public ApplicationResponse getMyApplication() {
        User applicant = getCurrentUser();
        InstructorApplication application = applicationRepository.findByApplicantId(applicant.getId())
                .orElseThrow(() -> new ResourceNotFoundException("No instructor application found"));
        return mapToResponse(application);
    }

    @Transactional(readOnly = true)
    public PageResponse<ApplicationResponse> getPendingApplications(int page, int size) {
        return getApplications(ApplicationStatus.PENDING, page, size);
    }

    @Transactional(readOnly = true)
    public PageResponse<ApplicationResponse> getApplications(ApplicationStatus status, int page, int size) {
        Pageable pageable = PageResponse.pageRequest(page, size, Sort.by("appliedAt").descending());
        Page<InstructorApplication> result = status != null
                ? applicationRepository.findByStatus(status, pageable)
                : applicationRepository.findAll(pageable);
        return PageResponse.from(result.map(this::mapToResponse));
    }

    @Transactional
    public ApplicationResponse reviewApplication(Long applicationId, ReviewRequest request) {
        if (request.getDecision() != ApplicationStatus.APPROVED
                && request.getDecision() != ApplicationStatus.REJECTED) {
            throw new BusinessValidationException("Decision must be APPROVED or REJECTED");
        }

        if (request.getDecision() == ApplicationStatus.REJECTED
                && (request.getRejectionReason() == null || request.getRejectionReason().isBlank())) {
            throw new BusinessValidationException(
                    "Rejection reason is required when rejecting an application"
            );
        }

        User admin = getCurrentUser();
        InstructorApplication application = applicationRepository.findById(applicationId)
                .orElseThrow(() -> new ResourceNotFoundException("Application not found"));

        if (application.getStatus() != ApplicationStatus.PENDING) {
            throw new ConflictException("Application has already been reviewed");
        }

        application.setStatus(request.getDecision());
        application.setRejectionReason(request.getDecision() == ApplicationStatus.REJECTED
                ? request.getRejectionReason().trim()
                : null);
        application.setReviewedAt(LocalDateTime.now());
        application.setReviewedBy(admin);

        User applicant = application.getApplicant();
        if (request.getDecision() == ApplicationStatus.APPROVED) {
            applicant.setRole(Role.INSTRUCTOR);
            userRepository.save(applicant);
        }

        InstructorApplication saved = applicationRepository.save(application);
        String action = request.getDecision() == ApplicationStatus.APPROVED
                ? "INSTRUCTOR_APPLICATION_APPROVED"
                : "INSTRUCTOR_APPLICATION_REJECTED";
        adminAuditService.record(
                admin,
                action,
                "INSTRUCTOR_APPLICATION",
                saved.getId(),
                "Applicant: " + applicant.getEmail()
        );

        if (request.getDecision() == ApplicationStatus.APPROVED) {
            schedulePostCommitEmail(
                    applicant.getEmail(),
                    "Your Instructor Application is Approved!",
                    templateService.instructorApprovedEmail(applicant.getFirstName())
            );
        } else {
            schedulePostCommitEmail(
                    applicant.getEmail(),
                    "Instructor Application Update",
                    templateService.instructorRejectedEmail(applicant.getFirstName(), saved.getRejectionReason())
            );
        }

        return mapToResponse(saved);
    }

    private User getCurrentUser() {
        String email = SecurityContextHolder.getContext().getAuthentication().getName();
        return userRepository.findByEmailIgnoreCase(email)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }

    private ApplicationResponse mapToResponse(InstructorApplication a) {
        return ApplicationResponse.builder()
                .id(a.getId())
                .applicantId(a.getApplicant().getId())
                .applicantName(a.getApplicant().getFirstName() + " " + a.getApplicant().getLastName())
                .applicantEmail(a.getApplicant().getEmail())
                .expertise(a.getExpertise())
                .experience(a.getExperience())
                .reason(a.getReason())
                .status(a.getStatus())
                .rejectionReason(a.getRejectionReason())
                .appliedAt(a.getAppliedAt())
                .reviewedAt(a.getReviewedAt())
                .reviewedById(a.getReviewedBy() != null ? a.getReviewedBy().getId() : null)
                .reviewedByName(
                        a.getReviewedBy() != null
                                ? a.getReviewedBy().getFirstName() + " " + a.getReviewedBy().getLastName()
                                : null
                )
                .build();
    }

    private void schedulePostCommitEmail(String to, String subject, String htmlBody) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    emailService.sendEmail(to, subject, htmlBody);
                }
            });
        } else {
            emailService.sendEmail(to, subject, htmlBody);
        }
    }
}
