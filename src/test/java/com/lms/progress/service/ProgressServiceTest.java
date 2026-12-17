package com.lms.progress.service;

import com.lms.assessment.event.QuizPassedEvent;
import com.lms.assessment.repository.QuizRepository;
import com.lms.assessment.repository.SubmissionRepository;
import com.lms.course.entity.Course;
import com.lms.course.entity.CourseStatus;
import com.lms.course.entity.Lesson;
import com.lms.course.entity.LessonType;
import com.lms.course.entity.Module;
import com.lms.course.repository.CourseRepository;
import com.lms.course.repository.LessonRepository;
import com.lms.course.service.CourseAccessHelper;
import com.lms.enrollment.entity.Enrollment;
import com.lms.enrollment.entity.EnrollmentStatus;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.exception.ForbiddenOperationException;
import com.lms.exception.ResourceNotFoundException;
import com.lms.media.service.MediaService;
import com.lms.notification.service.EmailService;
import com.lms.notification.service.EmailTemplateService;
import com.lms.progress.dto.CourseProgressResponse;
import com.lms.progress.dto.LessonProgressRequest;
import com.lms.progress.dto.LessonProgressResponse;
import com.lms.progress.entity.Certificate;
import com.lms.progress.entity.LessonProgress;
import com.lms.progress.repository.CertificateRepository;
import com.lms.progress.repository.LessonProgressRepository;
import com.lms.user.entity.Role;
import com.lms.user.entity.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProgressServiceTest {

    @Mock private LessonProgressRepository progressRepository;
    @Mock private CertificateRepository certificateRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private LessonRepository lessonRepository;
    @Mock private QuizRepository quizRepository;
    @Mock private SubmissionRepository submissionRepository;
    @Mock private EnrollmentRepository enrollmentRepository;
    @Mock private CourseAccessHelper courseAccessHelper;
    @Mock private EmailService emailService;
    @Mock private EmailTemplateService templateService;
    @Mock private CertificatePdfService certificatePdfService;
    @Mock private MediaService mediaService;

    @InjectMocks
    private ProgressService progressService;

    private User student;
    private User otherStudent;
    private Course course;
    private Lesson lesson;
    private Enrollment enrollment;

    @BeforeEach
    void setUp() {
        student = User.builder().id(10L).email("stud@lms.local").firstName("Alex").lastName("Ray").role(Role.STUDENT).build();
        otherStudent = User.builder().id(11L).email("other@lms.local").firstName("Sam").lastName("Lee").role(Role.STUDENT).build();
        course = Course.builder().id(100L).title("Spring Pro").status(CourseStatus.PUBLISHED).build();
        Module module = Module.builder().id(50L).course(course).title("Core").build();
        lesson = Lesson.builder().id(200L).module(module).title("Intro").type(LessonType.VIDEO).build();
        enrollment = Enrollment.builder().id(300L).student(student).course(course).status(EnrollmentStatus.ACTIVE).build();
    }

    @Test
    void updateProgress_rejectsUnenrolledStudent() {
        LessonProgressRequest req = new LessonProgressRequest();
        req.setWatchedSeconds(30);
        req.setCompleted(true);

        when(courseAccessHelper.getCurrentUser()).thenReturn(student);
        when(lessonRepository.findWithCourseById(200L)).thenReturn(Optional.of(lesson));
        when(enrollmentRepository.existsByStudentIdAndCourseIdAndStatusNot(10L, 100L, EnrollmentStatus.DROPPED))
                .thenReturn(false);

        assertThatThrownBy(() -> progressService.updateProgress(200L, req))
                .isInstanceOf(ForbiddenOperationException.class);
    }

    @Test
    void updateProgress_preservesMaxWatchedSecondsAndCompletedState() {
        LessonProgress existing = LessonProgress.builder()
                .id(1L).student(student).lesson(lesson).course(course)
                .watchedSeconds(120).completed(true).completedAt(LocalDateTime.now()).build();

        LessonProgressRequest req = new LessonProgressRequest();
        req.setWatchedSeconds(45);
        req.setCompleted(false);

        when(courseAccessHelper.getCurrentUser()).thenReturn(student);
        when(lessonRepository.findWithCourseById(200L)).thenReturn(Optional.of(lesson));
        when(enrollmentRepository.existsByStudentIdAndCourseIdAndStatusNot(10L, 100L, EnrollmentStatus.DROPPED))
                .thenReturn(true);
        when(progressRepository.findByStudentIdAndLessonId(10L, 200L)).thenReturn(Optional.of(existing));
        when(progressRepository.save(any(LessonProgress.class))).thenAnswer(inv -> inv.getArgument(0));
        when(certificateRepository.existsByStudentIdAndCourseId(10L, 100L)).thenReturn(true);

        LessonProgressResponse res = progressService.updateProgress(200L, req);

        assertThat(res.getWatchedSeconds()).isEqualTo(120);
        assertThat(res.isCompleted()).isTrue();
    }

    @Test
    void certificateIssuance_waitsUntilPublishedQuizzesArePassed() throws Exception {
        when(certificateRepository.existsByStudentIdAndCourseId(10L, 100L)).thenReturn(false);
        when(lessonRepository.countLessonsByCourseId(100L)).thenReturn(2L);
        when(progressRepository.countByStudentIdAndCourseIdAndCompleted(10L, 100L, true)).thenReturn(2L);
        when(quizRepository.countByCourseIdAndPublishedTrue(100L)).thenReturn(1L);
        when(submissionRepository.countByStudentIdAndQuizCourseIdAndQuizPublishedTrueAndPassedTrue(10L, 100L))
                .thenReturn(0L);

        progressService.checkAndIssueCertificate(10L, 100L);
        verify(certificateRepository, never()).save(any());

        when(submissionRepository.countByStudentIdAndQuizCourseIdAndQuizPublishedTrueAndPassedTrue(10L, 100L))
                .thenReturn(1L);
        when(enrollmentRepository.findByStudentIdAndCourseId(10L, 100L)).thenReturn(Optional.of(enrollment));
        when(certificateRepository.save(any(Certificate.class))).thenAnswer(inv -> inv.getArgument(0));
        when(certificatePdfService.generateCertificate(any(Certificate.class))).thenReturn("pdf".getBytes());
        when(mediaService.uploadCertificate(anyString(), any())).thenReturn("certificates/LMS-2026-TEST.pdf");
        when(templateService.certificateEmail(anyString(), anyString(), anyString())).thenReturn("<html>cert</html>");

        progressService.onQuizPassed(new QuizPassedEvent(10L, 100L));

        assertThat(enrollment.getStatus()).isEqualTo(EnrollmentStatus.COMPLETED);
        verify(certificateRepository, times(2)).save(any(Certificate.class));
        verify(emailService).sendEmail(eq("stud@lms.local"), contains("Certificate Earned"), eq("<html>cert</html>"));
    }

    @Test
    void getCertificateDownloadUrl_enforcesOwnershipAndLazilyRegeneratesPdf() throws Exception {
        Certificate cert = Certificate.builder()
                .id(5L).student(student).course(course).certificateNumber("LMS-2026-ABCD1234").pdfKey(null).build();

        when(courseAccessHelper.getCurrentUser()).thenReturn(otherStudent);
        when(certificateRepository.findByCertificateNumber("LMS-2026-ABCD1234")).thenReturn(Optional.of(cert));

        assertThatThrownBy(() -> progressService.getCertificateDownloadUrl("LMS-2026-ABCD1234"))
                .isInstanceOf(ForbiddenOperationException.class);

        when(courseAccessHelper.getCurrentUser()).thenReturn(student);
        when(certificatePdfService.generateCertificate(cert)).thenReturn("pdf".getBytes());
        when(mediaService.uploadCertificate("LMS-2026-ABCD1234", "pdf".getBytes()))
                .thenReturn("certificates/LMS-2026-ABCD1234.pdf");
        when(certificateRepository.save(cert)).thenReturn(cert);
        when(mediaService.generatePresignedUrl("certificates/LMS-2026-ABCD1234.pdf"))
                .thenReturn("http://localhost:9000/signed-cert.pdf");

        Map<String, String> res = progressService.getCertificateDownloadUrl("LMS-2026-ABCD1234");
        assertThat(res.get("downloadUrl")).isEqualTo("http://localhost:9000/signed-cert.pdf");
        assertThat(cert.getPdfKey()).isEqualTo("certificates/LMS-2026-ABCD1234.pdf");
    }

    @Test
    void verifyCertificate_throwsNotFoundWhenMissingAndCourseProgressShowsQuizGate() {
        when(certificateRepository.findByCertificateNumber("MISSING")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> progressService.verifyCertificate("MISSING"))
                .isInstanceOf(ResourceNotFoundException.class);

        when(courseAccessHelper.getCurrentUser()).thenReturn(student);
        when(courseRepository.findById(100L)).thenReturn(Optional.of(course));
        when(enrollmentRepository.existsByStudentIdAndCourseIdAndStatusNot(10L, 100L, EnrollmentStatus.DROPPED))
                .thenReturn(true);
        when(lessonRepository.countLessonsByCourseId(100L)).thenReturn(2L);
        when(progressRepository.countByStudentIdAndCourseIdAndCompleted(10L, 100L, true)).thenReturn(2L);
        when(quizRepository.countByCourseIdAndPublishedTrue(100L)).thenReturn(1L);
        when(submissionRepository.countByStudentIdAndQuizCourseIdAndQuizPublishedTrueAndPassedTrue(10L, 100L))
                .thenReturn(0L);
        when(certificateRepository.findByStudentIdAndCourseId(10L, 100L)).thenReturn(Optional.empty());
        when(progressRepository.findByStudentIdAndCourseId(10L, 100L)).thenReturn(List.of());

        CourseProgressResponse progress = progressService.getCourseProgress(100L);
        assertThat(progress.getProgressPercentage()).isEqualTo(100.0);
        assertThat(progress.isAllQuizzesPassed()).isFalse();
        assertThat(progress.isCourseCompleted()).isFalse();
    }
}
