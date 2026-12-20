package com.lms.instructor.service;

import com.lms.admin.service.AdminAuditService;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class InstructorApplicationServiceTest {

    @Mock private InstructorApplicationRepository applicationRepository;
    @Mock private UserRepository userRepository;
    @Mock private EmailService emailService;
    @Mock private AdminAuditService adminAuditService;

    private InstructorApplicationService service;
    private User student;
    private User admin;

    @BeforeEach
    void setUp() {
        service = new InstructorApplicationService(
                applicationRepository,
                userRepository,
                emailService,
                new EmailTemplateService(),
                adminAuditService
        );
        student = User.builder().id(10L).email("student@lms.com").firstName("Riya").lastName("Kapoor").role(Role.STUDENT).enabled(true).build();
        admin = User.builder().id(1L).email("admin@lms.com").firstName("Super").lastName("Admin").role(Role.ADMIN).enabled(true).build();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void authenticateAs(User user) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user.getEmail(), null, user.getAuthorities())
        );
        when(userRepository.findByEmailIgnoreCase(user.getEmail())).thenReturn(Optional.of(user));
    }

    @Test
    void apply_newApplication_savesPendingAndTrims() {
        authenticateAs(student);
        when(applicationRepository.findByApplicantId(10L)).thenReturn(Optional.empty());
        when(applicationRepository.save(any(InstructorApplication.class))).thenAnswer(inv -> {
            InstructorApplication a = inv.getArgument(0);
            a.setId(5L);
            return a;
        });

        ApplicationRequest req = new ApplicationRequest();
        req.setExpertise("  Java, Spring Boot ");
        req.setExperience("  5 years backend  ");
        req.setReason("  Love teaching  ");

        ApplicationResponse resp = service.apply(req);

        assertThat(resp.getId()).isEqualTo(5L);
        assertThat(resp.getStatus()).isEqualTo(ApplicationStatus.PENDING);
        assertThat(resp.getExpertise()).isEqualTo("Java, Spring Boot");
    }

    @Test
    void apply_alreadyInstructor_throwsConflict() {
        student.setRole(Role.INSTRUCTOR);
        authenticateAs(student);

        ApplicationRequest req = new ApplicationRequest();
        req.setExpertise("Java");
        req.setExperience("5y");
        req.setReason("Teach");

        assertThatThrownBy(() -> service.apply(req))
                .isInstanceOf(ConflictException.class);
        verify(applicationRepository, never()).save(any());
    }

    @Test
    void apply_afterRejection_resetsExistingApplicationToPending() {
        authenticateAs(student);
        InstructorApplication rejected = InstructorApplication.builder()
                .id(7L)
                .applicant(student)
                .expertise("Old")
                .experience("Old")
                .reason("Old")
                .status(ApplicationStatus.REJECTED)
                .rejectionReason("Need more detail")
                .reviewedAt(LocalDateTime.now().minusDays(1))
                .reviewedBy(admin)
                .build();

        when(applicationRepository.findByApplicantId(10L)).thenReturn(Optional.of(rejected));
        when(applicationRepository.save(rejected)).thenReturn(rejected);

        ApplicationRequest req = new ApplicationRequest();
        req.setExpertise("Java 21");
        req.setExperience("6 years");
        req.setReason("Detailed syllabus");

        ApplicationResponse resp = service.apply(req);

        assertThat(resp.getId()).isEqualTo(7L);
        assertThat(resp.getStatus()).isEqualTo(ApplicationStatus.PENDING);
        assertThat(resp.getRejectionReason()).isNull();
        assertThat(resp.getReviewedAt()).isNull();
        assertThat(resp.getReviewedByName()).isNull();
        assertThat(resp.getExpertise()).isEqualTo("Java 21");
    }

    @Test
    void getMyApplication_notFound_throwsResourceNotFound() {
        authenticateAs(student);
        when(applicationRepository.findByApplicantId(10L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getMyApplication())
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void reviewApplication_pendingDecision_throwsBusinessValidation() {
        ReviewRequest req = new ReviewRequest();
        req.setDecision(ApplicationStatus.PENDING);

        assertThatThrownBy(() -> service.reviewApplication(7L, req))
                .isInstanceOf(BusinessValidationException.class)
                .hasMessage("Decision must be APPROVED or REJECTED");
    }

    @Test
    void reviewApplication_rejectedWithoutReason_throwsBusinessValidation() {
        ReviewRequest req = new ReviewRequest();
        req.setDecision(ApplicationStatus.REJECTED);
        req.setRejectionReason("   ");

        assertThatThrownBy(() -> service.reviewApplication(7L, req))
                .isInstanceOf(BusinessValidationException.class);
    }

    @Test
    void reviewApplication_approve_upgradesRoleToInstructorAndSendsEmail() {
        authenticateAs(admin);
        InstructorApplication pending = InstructorApplication.builder()
                .id(7L).applicant(student).expertise("Java").experience("5y").reason("Teach")
                .status(ApplicationStatus.PENDING).build();

        when(applicationRepository.findById(7L)).thenReturn(Optional.of(pending));
        when(applicationRepository.save(pending)).thenReturn(pending);

        ReviewRequest req = new ReviewRequest();
        req.setDecision(ApplicationStatus.APPROVED);

        ApplicationResponse resp = service.reviewApplication(7L, req);

        assertThat(resp.getStatus()).isEqualTo(ApplicationStatus.APPROVED);
        assertThat(student.getRole()).isEqualTo(Role.INSTRUCTOR);
        verify(userRepository).save(student);
        verify(emailService).sendEmail(eq("student@lms.com"), anyString(), anyString());
    }

    @Test
    void reviewApplication_alreadyReviewed_throwsConflict() {
        authenticateAs(admin);
        InstructorApplication approved = InstructorApplication.builder()
                .id(7L).applicant(student).status(ApplicationStatus.APPROVED).build();
        when(applicationRepository.findById(7L)).thenReturn(Optional.of(approved));

        ReviewRequest req = new ReviewRequest();
        req.setDecision(ApplicationStatus.REJECTED);
        req.setRejectionReason("Late");

        assertThatThrownBy(() -> service.reviewApplication(7L, req))
                .isInstanceOf(ConflictException.class);
    }
}
