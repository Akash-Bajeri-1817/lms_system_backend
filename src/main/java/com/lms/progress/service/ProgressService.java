package com.lms.progress.service;

import com.lms.assessment.event.QuizPassedEvent;
import com.lms.assessment.repository.QuizRepository;
import com.lms.assessment.repository.SubmissionRepository;
import com.lms.course.entity.Course;
import com.lms.course.entity.CourseStatus;
import com.lms.course.entity.Lesson;
import com.lms.course.repository.CourseRepository;
import com.lms.course.repository.LessonRepository;
import com.lms.course.service.CourseAccessHelper;
import com.lms.enrollment.entity.Enrollment;
import com.lms.enrollment.entity.EnrollmentStatus;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.exception.ExternalServiceException;
import com.lms.exception.ForbiddenOperationException;
import com.lms.exception.ResourceNotFoundException;
import com.lms.media.service.MediaService;
import com.lms.notification.service.EmailService;
import com.lms.notification.service.EmailTemplateService;
import com.lms.progress.dto.CertificateResponse;
import com.lms.progress.dto.CourseProgressResponse;
import com.lms.progress.dto.LessonProgressRequest;
import com.lms.progress.dto.LessonProgressResponse;
import com.lms.progress.entity.Certificate;
import com.lms.progress.entity.LessonProgress;
import com.lms.progress.repository.CertificateRepository;
import com.lms.progress.repository.LessonProgressRepository;
import com.lms.user.entity.Role;
import com.lms.user.entity.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.time.Year;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Tracks lesson watch progress for enrolled learners and issues verified PDF certificates on completion.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProgressService {

    private final LessonProgressRepository progressRepository;
    private final CertificateRepository certificateRepository;
    private final CourseRepository courseRepository;
    private final LessonRepository lessonRepository;
    private final QuizRepository quizRepository;
    private final SubmissionRepository submissionRepository;
    private final EnrollmentRepository enrollmentRepository;
    private final CourseAccessHelper courseAccessHelper;
    private final EmailService emailService;
    private final EmailTemplateService templateService;
    private final CertificatePdfService certificatePdfService;
    private final MediaService mediaService;

    @Transactional
    public LessonProgressResponse updateProgress(Long lessonId, LessonProgressRequest request) {
        User student = courseAccessHelper.getCurrentUser();
        Lesson lesson = lessonRepository.findWithCourseById(lessonId)
                .orElseThrow(() -> new ResourceNotFoundException("Lesson not found"));
        Course course = lesson.getModule().getCourse();

        assertActiveEnrollment(course, student);

        LessonProgress progress = progressRepository
                .findByStudentIdAndLessonId(student.getId(), lessonId)
                .orElseGet(() -> LessonProgress.builder()
                        .student(student)
                        .lesson(lesson)
                        .course(course)
                        .watchedSeconds(0)
                        .completed(false)
                        .build());

        int incomingWatched = request.getWatchedSeconds() != null ? request.getWatchedSeconds() : 0;
        int currentWatched = progress.getWatchedSeconds() != null ? progress.getWatchedSeconds() : 0;
        progress.setWatchedSeconds(Math.max(currentWatched, incomingWatched));

        boolean newlyCompleted = request.isCompleted() && !progress.isCompleted();
        if (newlyCompleted) {
            progress.setCompleted(true);
            progress.setCompletedAt(LocalDateTime.now());
            log.info("Student {} completed lesson {} in course {}", student.getEmail(), lessonId, course.getId());
        }

        LessonProgress saved = progressRepository.save(progress);

        if (saved.isCompleted()) {
            checkAndIssueCertificate(student.getId(), course.getId());
        }

        return mapToProgressResponse(saved);
    }

    @Transactional(readOnly = true)
    public CourseProgressResponse getCourseProgress(Long courseId) {
        User student = courseAccessHelper.getCurrentUser();
        Course course = courseRepository.findById(courseId)
                .orElseThrow(() -> new ResourceNotFoundException("Course not found"));

        assertActiveEnrollment(course, student);

        long totalLessons = lessonRepository.countLessonsByCourseId(courseId);
        long completedLessons = progressRepository.countByStudentIdAndCourseIdAndCompleted(
                student.getId(), courseId, true);

        long totalQuizzes = quizRepository.countByCourseIdAndPublishedTrue(courseId);
        long passedQuizzes = totalQuizzes > 0
                ? submissionRepository.countByStudentIdAndQuizCourseIdAndQuizPublishedTrueAndPassedTrue(
                        student.getId(), courseId)
                : 0L;
        boolean allQuizzesPassed = passedQuizzes >= totalQuizzes;

        double percentage = totalLessons > 0 ? (completedLessons * 100.0) / totalLessons : 0.0;
        boolean lessonsComplete = totalLessons > 0 && completedLessons >= totalLessons;
        boolean courseCompleted = lessonsComplete && allQuizzesPassed;

        CertificateResponse certificateResponse = certificateRepository
                .findByStudentIdAndCourseId(student.getId(), courseId)
                .map(this::mapToCertificateResponse)
                .orElse(null);

        List<LessonProgressResponse> lessonProgress = progressRepository
                .findByStudentIdAndCourseId(student.getId(), courseId)
                .stream()
                .map(this::mapToProgressResponse)
                .toList();

        return CourseProgressResponse.builder()
                .courseId(courseId)
                .courseTitle(course.getTitle())
                .totalLessons(totalLessons)
                .completedLessons(completedLessons)
                .totalQuizzes(totalQuizzes)
                .passedQuizzes(passedQuizzes)
                .allQuizzesPassed(allQuizzesPassed)
                .progressPercentage(Math.round(percentage * 100.0) / 100.0)
                .courseCompleted(courseCompleted)
                .certificate(certificateResponse)
                .lessonProgress(lessonProgress)
                .build();
    }

    @Transactional(readOnly = true)
    public List<CertificateResponse> getMyCertificates() {
        User student = courseAccessHelper.getCurrentUser();
        return certificateRepository.findByStudentIdOrderByIssuedAtDesc(student.getId())
                .stream()
                .map(this::mapToCertificateResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public CertificateResponse verifyCertificate(String certificateNumber) {
        return certificateRepository.findByCertificateNumber(certificateNumber.trim())
                .map(this::mapToCertificateResponse)
                .orElseThrow(() -> new ResourceNotFoundException("Certificate not found or invalid"));
    }

    @Transactional
    public Map<String, String> getCertificateDownloadUrl(String certificateNumber) {
        User currentUser = courseAccessHelper.getCurrentUser();
        Certificate cert = certificateRepository.findByCertificateNumber(certificateNumber.trim())
                .orElseThrow(() -> new ResourceNotFoundException("Certificate not found"));

        if (currentUser.getRole() != Role.ADMIN
                && !cert.getStudent().getId().equals(currentUser.getId())) {
            throw new ForbiddenOperationException("You do not have permission to download this certificate");
        }

        if (cert.getPdfKey() == null || cert.getPdfKey().isBlank()) {
            try {
                byte[] pdfBytes = certificatePdfService.generateCertificate(cert);
                String pdfKey = mediaService.uploadCertificate(cert.getCertificateNumber(), pdfBytes);
                cert.setPdfKey(pdfKey);
                cert = certificateRepository.save(cert);
            } catch (Exception ex) {
                log.error("Lazy certificate PDF generation failed for {}: {}", certificateNumber, ex.getMessage());
                throw new ExternalServiceException("Failed to generate certificate PDF", ex);
            }
        }

        String downloadUrl = mediaService.generatePresignedUrl(cert.getPdfKey());
        return Map.of(
                "certificateNumber", cert.getCertificateNumber(),
                "downloadUrl", downloadUrl
        );
    }

    @EventListener
    @Transactional
    public void onQuizPassed(QuizPassedEvent event) {
        checkAndIssueCertificate(event.studentId(), event.courseId());
    }

    @Transactional
    public void checkAndIssueCertificate(Long studentId, Long courseId) {
        if (certificateRepository.existsByStudentIdAndCourseId(studentId, courseId)) {
            return;
        }

        long totalLessons = lessonRepository.countLessonsByCourseId(courseId);
        if (totalLessons <= 0) {
            return;
        }

        long completedLessons = progressRepository.countByStudentIdAndCourseIdAndCompleted(
                studentId, courseId, true);
        if (completedLessons < totalLessons) {
            return;
        }

        long totalQuizzes = quizRepository.countByCourseIdAndPublishedTrue(courseId);
        if (totalQuizzes > 0) {
            long passedQuizzes = submissionRepository
                    .countByStudentIdAndQuizCourseIdAndQuizPublishedTrueAndPassedTrue(studentId, courseId);
            if (passedQuizzes < totalQuizzes) {
                return;
            }
        }

        Enrollment enrollment = enrollmentRepository.findByStudentIdAndCourseId(studentId, courseId)
                .filter(e -> e.getStatus() != EnrollmentStatus.DROPPED)
                .orElse(null);
        if (enrollment == null) {
            return;
        }

        User student = enrollment.getStudent();
        Course course = enrollment.getCourse();

        if (enrollment.getStatus() == EnrollmentStatus.ACTIVE) {
            enrollment.setStatus(EnrollmentStatus.COMPLETED);
            enrollment.setCompletedAt(LocalDateTime.now());
            enrollmentRepository.save(enrollment);
        }

        String certNumber = generateCertificateNumber();
        Certificate saved = certificateRepository.save(Certificate.builder()
                .student(student)
                .course(course)
                .certificateNumber(certNumber)
                .build());

        try {
            byte[] pdfBytes = certificatePdfService.generateCertificate(saved);
            String pdfKey = mediaService.uploadCertificate(certNumber, pdfBytes);
            saved.setPdfKey(pdfKey);
            saved = certificateRepository.save(saved);
            log.info("Certificate PDF uploaded: {}", pdfKey);
        } catch (Exception ex) {
            log.error("Failed to generate/upload certificate PDF for {}: {}", certNumber, ex.getMessage());
        }

        String email = student.getEmail();
        String firstName = student.getFirstName();
        String courseTitle = course.getTitle();
        String issuedNumber = saved.getCertificateNumber();

        schedulePostCommit(() -> emailService.sendEmail(
                email,
                "Certificate Earned — " + courseTitle,
                templateService.certificateEmail(firstName, courseTitle, issuedNumber)
        ));
    }

    private void assertActiveEnrollment(Course course, User student) {
        if (course.getStatus() != CourseStatus.PUBLISHED) {
            throw new ResourceNotFoundException("Course not found");
        }
        boolean enrolled = enrollmentRepository.existsByStudentIdAndCourseIdAndStatusNot(
                student.getId(), course.getId(), EnrollmentStatus.DROPPED);
        if (!enrolled) {
            throw new ForbiddenOperationException("You must have an active enrollment in this course");
        }
    }

    private String generateCertificateNumber() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase(Locale.ROOT);
        return String.format("LMS-%d-%s", Year.now().getValue(), suffix);
    }

    private LessonProgressResponse mapToProgressResponse(LessonProgress p) {
        return LessonProgressResponse.builder()
                .lessonId(p.getLesson().getId())
                .lessonTitle(p.getLesson().getTitle())
                .completed(p.isCompleted())
                .watchedSeconds(p.getWatchedSeconds())
                .completedAt(p.getCompletedAt())
                .build();
    }

    private CertificateResponse mapToCertificateResponse(Certificate c) {
        return CertificateResponse.builder()
                .id(c.getId())
                .courseId(c.getCourse().getId())
                .studentId(c.getStudent().getId())
                .studentName((c.getStudent().getFirstName() + " " + c.getStudent().getLastName()).trim())
                .courseTitle(c.getCourse().getTitle())
                .certificateNumber(c.getCertificateNumber())
                .issuedAt(c.getIssuedAt())
                .build();
    }

    private void schedulePostCommit(Runnable task) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }
}
