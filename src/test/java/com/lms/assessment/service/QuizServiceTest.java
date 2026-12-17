package com.lms.assessment.service;

import com.lms.assessment.dto.*;
import com.lms.assessment.entity.*;
import com.lms.assessment.repository.QuizRepository;
import com.lms.assessment.repository.SubmissionRepository;
import com.lms.common.PageResponse;
import com.lms.course.entity.Course;
import com.lms.course.entity.CourseStatus;
import com.lms.course.repository.CourseRepository;
import com.lms.course.service.CourseAccessHelper;
import com.lms.enrollment.entity.EnrollmentStatus;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.exception.BusinessValidationException;
import com.lms.exception.ConflictException;
import com.lms.exception.ForbiddenOperationException;
import com.lms.notification.service.EmailService;
import com.lms.notification.service.EmailTemplateService;
import com.lms.user.entity.Role;
import com.lms.user.entity.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class QuizServiceTest {

    @Mock private QuizRepository quizRepository;
    @Mock private SubmissionRepository submissionRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private EnrollmentRepository enrollmentRepository;
    @Mock private CourseAccessHelper courseAccessHelper;
    @Mock private EmailService emailService;
    @Mock private EmailTemplateService templateService;
    @Mock private ApplicationEventPublisher applicationEventPublisher;

    @InjectMocks
    private QuizService quizService;

    private User instructor;
    private User student;
    private Course course;
    private Quiz quiz;
    private Question q1;
    private Question q2;
    private Option q1Right;
    private Option q1Wrong;
    private Option q2Right;
    private Option q2Wrong;

    @BeforeEach
    void setUp() {
        instructor = User.builder().id(10L).email("inst@lms.local").firstName("Inst").lastName("One").role(Role.INSTRUCTOR).build();
        student = User.builder().id(20L).email("stud@lms.local").firstName("Alex").lastName("Doe").role(Role.STUDENT).build();
        course = Course.builder().id(100L).title("Java Core").status(CourseStatus.PUBLISHED).instructor(instructor).build();

        q1 = Question.builder().id(1001L).questionText("2 + 2 = ?").marks(2).position(0).build();
        q1Right = Option.builder().id(2001L).question(q1).optionText("4").correct(true).build();
        q1Wrong = Option.builder().id(2002L).question(q1).optionText("5").correct(false).build();
        q1.setOptions(List.of(q1Right, q1Wrong));

        q2 = Question.builder().id(1002L).questionText("Sky color?").marks(2).position(1).build();
        q2Right = Option.builder().id(2003L).question(q2).optionText("Blue").correct(true).build();
        q2Wrong = Option.builder().id(2004L).question(q2).optionText("Green").correct(false).build();
        q2.setOptions(List.of(q2Right, q2Wrong));

        quiz = Quiz.builder()
                .id(500L)
                .course(course)
                .title("Midterm Quiz")
                .passingScore(50)
                .totalMarks(4)
                .published(true)
                .questions(new java.util.ArrayList<>(List.of(q1, q2)))
                .build();
        q1.setQuiz(quiz);
        q2.setQuiz(quiz);
    }

    @Test
    void createQuiz_calculatesMarksAndRejectsInvalidCorrectCount() {
        QuizRequest validReq = buildQuizRequest(true, false);
        when(courseAccessHelper.getCurrentUser()).thenReturn(instructor);
        when(courseRepository.findById(100L)).thenReturn(Optional.of(course));
        when(quizRepository.save(any(Quiz.class))).thenAnswer(inv -> {
            Quiz q = inv.getArgument(0);
            q.setId(501L);
            return q;
        });

        QuizResponse res = quizService.createQuiz(100L, validReq);
        assertThat(res.getTotalMarks()).isEqualTo(5);
        assertThat(res.isPublished()).isFalse();
        assertThat(res.getQuestions().get(0).getOptions().get(0).getCorrect()).isTrue();

        QuizRequest badReq = buildQuizRequest(true, true);
        assertThatThrownBy(() -> quizService.createQuiz(100L, badReq))
                .isInstanceOf(BusinessValidationException.class)
                .hasMessageContaining("exactly one correct answer");
    }

    @Test
    void updateAndDeleteQuiz_blockedOnceSubmissionsExist() {
        when(courseAccessHelper.getCurrentUser()).thenReturn(instructor);
        when(quizRepository.findWithCourseById(500L)).thenReturn(Optional.of(quiz));
        when(submissionRepository.existsByQuizId(500L)).thenReturn(true);

        QuizRequest req = buildQuizRequest(true, false);
        assertThatThrownBy(() -> quizService.updateQuiz(500L, req))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("submitted attempts");

        assertThatThrownBy(() -> quizService.deleteQuiz(500L))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("submissions");

        when(submissionRepository.existsByQuizId(500L)).thenReturn(false);
        quizService.deleteQuiz(500L);
        verify(quizRepository).delete(quiz);
    }

    @Test
    void submitQuiz_gradesPartialAndSkippedWithBreakdownAndEmail() {
        SubmitQuizRequest req = new SubmitQuizRequest();
        req.setAnswers(Map.of(1001L, 2001L)); // q1 correct (2/4 = 50%), q2 skipped

        when(courseAccessHelper.getCurrentUser()).thenReturn(student);
        when(quizRepository.findWithCourseById(500L)).thenReturn(Optional.of(quiz));
        when(courseAccessHelper.canManageCourse(course, student)).thenReturn(false);
        when(enrollmentRepository.existsByStudentIdAndCourseIdAndStatusNot(20L, 100L, EnrollmentStatus.DROPPED))
                .thenReturn(true);
        when(submissionRepository.existsByStudentIdAndQuizId(20L, 500L)).thenReturn(false);
        when(submissionRepository.save(any(Submission.class))).thenAnswer(inv -> {
            Submission s = inv.getArgument(0);
            s.setId(900L);
            return s;
        });
        when(templateService.quizResultEmail(anyString(), anyString(), anyInt(), anyInt(), anyString(), anyBoolean()))
                .thenReturn("<html>ok</html>");

        SubmissionResponse res = quizService.submitQuiz(500L, req);

        assertThat(res.getScore()).isEqualTo(2);
        assertThat(res.getTotalMarks()).isEqualTo(4);
        assertThat(res.getAttempted()).isEqualTo(1);
        assertThat(res.getPercentage()).isEqualByComparingTo(new BigDecimal("50.00"));
        assertThat(res.isPassed()).isTrue();
        assertThat(res.getAnswers()).hasSize(2);
        assertThat(res.getAnswers().get(0).isCorrect()).isTrue();
        assertThat(res.getAnswers().get(1).getSelectedOptionId()).isNull();
        assertThat(res.getAnswers().get(1).getCorrectOptionId()).isEqualTo(2003L);
        verify(emailService).sendEmail(eq("stud@lms.local"), anyString(), eq("<html>ok</html>"));
    }

    @Test
    void submitQuiz_rejectsUnenrolledWrongQuestionAndDuplicateAttempt() {
        SubmitQuizRequest req = new SubmitQuizRequest();
        req.setAnswers(Map.of(9999L, 2001L));

        when(courseAccessHelper.getCurrentUser()).thenReturn(student);
        when(quizRepository.findWithCourseById(500L)).thenReturn(Optional.of(quiz));
        when(courseAccessHelper.canManageCourse(course, student)).thenReturn(false);
        when(enrollmentRepository.existsByStudentIdAndCourseIdAndStatusNot(20L, 100L, EnrollmentStatus.DROPPED))
                .thenReturn(false);

        assertThatThrownBy(() -> quizService.submitQuiz(500L, req))
                .isInstanceOf(ForbiddenOperationException.class);

        when(enrollmentRepository.existsByStudentIdAndCourseIdAndStatusNot(20L, 100L, EnrollmentStatus.DROPPED))
                .thenReturn(true);
        assertThatThrownBy(() -> quizService.submitQuiz(500L, req))
                .isInstanceOf(BusinessValidationException.class)
                .hasMessageContaining("Invalid question ID");

        when(submissionRepository.existsByStudentIdAndQuizId(20L, 500L)).thenReturn(true);
        assertThatThrownBy(() -> quizService.submitQuiz(500L, req))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void getQuizResults_returnsPaginatedSummariesWithoutBreakdown() {
        Submission sub = Submission.builder()
                .id(77L).quiz(quiz).student(student).score(4).totalMarks(4)
                .totalQuestions(2).attempted(2).percentage(new BigDecimal("100.00")).passed(true).build();

        when(courseAccessHelper.getCurrentUser()).thenReturn(instructor);
        when(quizRepository.findWithCourseById(500L)).thenReturn(Optional.of(quiz));
        when(submissionRepository.findByQuizId(eq(500L), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(sub)));

        PageResponse<SubmissionResponse> page = quizService.getQuizResults(500L, 0, 10);
        assertThat(page.getTotalElements()).isEqualTo(1);
        assertThat(page.getContent().get(0).getStudentEmail()).isEqualTo("stud@lms.local");
        assertThat(page.getContent().get(0).getAnswers()).isNull();
    }

    private QuizRequest buildQuizRequest(boolean opt1Correct, boolean opt2Correct) {
        OptionRequest o1 = new OptionRequest();
        o1.setOptionText("Option A");
        o1.setCorrect(opt1Correct);
        OptionRequest o2 = new OptionRequest();
        o2.setOptionText("Option B");
        o2.setCorrect(opt2Correct);

        QuestionRequest q = new QuestionRequest();
        q.setQuestionText("Sample Question");
        q.setMarks(5);
        q.setOptions(List.of(o1, o2));

        QuizRequest req = new QuizRequest();
        req.setTitle("Sample Quiz");
        req.setPassingScore(70);
        req.setQuestions(List.of(q));
        return req;
    }
}
