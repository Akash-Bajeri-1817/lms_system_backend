package com.lms.assessment.service;

import com.lms.assessment.dto.*;
import com.lms.assessment.entity.*;
import com.lms.assessment.event.QuizPassedEvent;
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
import com.lms.exception.ResourceNotFoundException;
import com.lms.notification.service.EmailService;
import com.lms.notification.service.EmailTemplateService;
import com.lms.user.entity.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Manages quiz authoring, publishing, enrollment-gated student attempts, auto-grading, and result reviews.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QuizService {

    private final QuizRepository quizRepository;
    private final SubmissionRepository submissionRepository;
    private final CourseRepository courseRepository;
    private final EnrollmentRepository enrollmentRepository;
    private final CourseAccessHelper courseAccessHelper;
    private final EmailService emailService;
    private final EmailTemplateService templateService;
    private final ApplicationEventPublisher applicationEventPublisher;

    @Transactional
    public QuizResponse createQuiz(Long courseId, QuizRequest request) {
        User currentUser = courseAccessHelper.getCurrentUser();
        Course course = findCourse(courseId);
        courseAccessHelper.assertCanManageCourse(course, currentUser);

        Quiz quiz = Quiz.builder()
                .course(course)
                .title(request.getTitle().trim())
                .description(request.getDescription())
                .passingScore(request.getPassingScore())
                .timeLimit(request.getTimeLimit())
                .totalMarks(0)
                .published(false)
                .build();

        applyQuestions(quiz, request.getQuestions());
        Quiz saved = quizRepository.save(quiz);
        log.info("Quiz created: {} for course {}", saved.getId(), courseId);
        return mapToResponse(saved, true, true);
    }

    @Transactional
    public QuizResponse updateQuiz(Long quizId, QuizRequest request) {
        User currentUser = courseAccessHelper.getCurrentUser();
        Quiz quiz = findQuizWithCourse(quizId);
        courseAccessHelper.assertCanManageCourse(quiz.getCourse(), currentUser);

        if (submissionRepository.existsByQuizId(quizId)) {
            throw new ConflictException("Cannot edit a quiz after students have submitted attempts");
        }

        quiz.setTitle(request.getTitle().trim());
        quiz.setDescription(request.getDescription());
        quiz.setPassingScore(request.getPassingScore());
        quiz.setTimeLimit(request.getTimeLimit());
        applyQuestions(quiz, request.getQuestions());

        Quiz saved = quizRepository.save(quiz);
        log.info("Quiz updated: {}", quizId);
        return mapToResponse(saved, true, true);
    }

    @Transactional
    public QuizResponse publishQuiz(Long quizId) {
        User currentUser = courseAccessHelper.getCurrentUser();
        Quiz quiz = findQuizWithCourse(quizId);
        courseAccessHelper.assertCanManageCourse(quiz.getCourse(), currentUser);

        if (quiz.getQuestions().isEmpty()) {
            throw new BusinessValidationException("Quiz must contain at least one question before publishing");
        }
        if (quiz.isPublished()) {
            throw new ConflictException("Quiz is already published");
        }

        quiz.setPublished(true);
        Quiz saved = quizRepository.save(quiz);
        log.info("Quiz published: {}", quizId);
        return mapToResponse(saved, true, true);
    }

    @Transactional
    public void deleteQuiz(Long quizId) {
        User currentUser = courseAccessHelper.getCurrentUser();
        Quiz quiz = findQuizWithCourse(quizId);
        courseAccessHelper.assertCanManageCourse(quiz.getCourse(), currentUser);

        if (submissionRepository.existsByQuizId(quizId)) {
            throw new ConflictException("Cannot delete a quiz that already has student submissions");
        }

        quizRepository.delete(quiz);
        log.info("Quiz deleted: {}", quizId);
    }

    @Transactional(readOnly = true)
    public List<QuizResponse> getQuizzesByCourse(Long courseId) {
        User currentUser = courseAccessHelper.getCurrentUser();
        Course course = findCourse(courseId);
        boolean isManager = courseAccessHelper.canManageCourse(course, currentUser);

        if (!isManager) {
            assertStudentCourseAccess(course, currentUser);
            return quizRepository.findByCourseIdAndPublishedTrueOrderByCreatedAtDesc(courseId)
                    .stream()
                    .map(q -> mapToResponse(q, false, false))
                    .toList();
        }

        return quizRepository.findByCourseIdOrderByCreatedAtDesc(courseId)
                .stream()
                .map(q -> mapToResponse(q, false, false))
                .toList();
    }

    @Transactional(readOnly = true)
    public QuizResponse getQuizForStudent(Long quizId) {
        User currentUser = courseAccessHelper.getCurrentUser();
        Quiz quiz = findQuizWithCourse(quizId);
        assertLearnerOrManagerAccess(quiz.getCourse(), currentUser);

        if (!quiz.isPublished()) {
            throw new BusinessValidationException("Quiz is not available yet");
        }
        return mapToResponse(quiz, false, true);
    }

    @Transactional(readOnly = true)
    public QuizResponse getQuizForInstructor(Long quizId) {
        User currentUser = courseAccessHelper.getCurrentUser();
        Quiz quiz = findQuizWithCourse(quizId);
        courseAccessHelper.assertCanManageCourse(quiz.getCourse(), currentUser);
        return mapToResponse(quiz, true, true);
    }

    @Transactional
    public SubmissionResponse submitQuiz(Long quizId, SubmitQuizRequest request) {
        User student = courseAccessHelper.getCurrentUser();
        Quiz quiz = findQuizWithCourse(quizId);
        assertLearnerOrManagerAccess(quiz.getCourse(), student);

        if (!quiz.isPublished()) {
            throw new BusinessValidationException("Quiz is not available");
        }

        if (submissionRepository.existsByStudentIdAndQuizId(student.getId(), quizId)) {
            throw new ConflictException("You have already submitted this quiz");
        }

        Map<Long, Long> studentAnswers = request.getAnswers();
        Set<Long> validQuestionIds = quiz.getQuestions().stream()
                .map(Question::getId)
                .collect(Collectors.toSet());
        for (Long submittedQuestionId : studentAnswers.keySet()) {
            if (!validQuestionIds.contains(submittedQuestionId)) {
                throw new BusinessValidationException("Invalid question ID for this quiz: " + submittedQuestionId);
            }
        }

        int score = 0;
        int attempted = 0;
        List<SubmissionAnswer> submissionAnswers = new ArrayList<>();

        for (Question question : quiz.getQuestions()) {
            Long selectedOptionId = studentAnswers.get(question.getId());
            if (selectedOptionId != null) {
                attempted++;
                Option selectedOption = question.getOptions().stream()
                        .filter(o -> o.getId().equals(selectedOptionId))
                        .findFirst()
                        .orElseThrow(() -> new BusinessValidationException(
                                "Invalid option selected for question " + question.getId()));

                boolean isCorrect = selectedOption.isCorrect();
                if (isCorrect) {
                    score += question.getMarks();
                }

                submissionAnswers.add(SubmissionAnswer.builder()
                        .question(question)
                        .selectedOption(selectedOption)
                        .correct(isCorrect)
                        .build());
            } else {
                submissionAnswers.add(SubmissionAnswer.builder()
                        .question(question)
                        .selectedOption(null)
                        .correct(false)
                        .build());
            }
        }

        BigDecimal percentage = quiz.getTotalMarks() > 0
                ? BigDecimal.valueOf(score)
                        .multiply(BigDecimal.valueOf(100))
                        .divide(BigDecimal.valueOf(quiz.getTotalMarks()), 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;

        boolean passed = percentage.compareTo(BigDecimal.valueOf(quiz.getPassingScore())) >= 0;

        Submission submission = Submission.builder()
                .student(student)
                .quiz(quiz)
                .score(score)
                .totalMarks(quiz.getTotalMarks())
                .totalQuestions(quiz.getQuestions().size())
                .attempted(attempted)
                .percentage(percentage)
                .passed(passed)
                .build();

        submissionAnswers.forEach(a -> a.setSubmission(submission));
        submission.setAnswers(submissionAnswers);

        Submission saved = submissionRepository.save(submission);
        if (saved.isPassed()) {
            applicationEventPublisher.publishEvent(new QuizPassedEvent(student.getId(), quiz.getCourse().getId()));
        }
        String studentEmail = student.getEmail();
        String studentFirstName = student.getFirstName();
        String quizTitle = quiz.getTitle();
        int finalScore = saved.getScore();
        int finalTotalMarks = saved.getTotalMarks();
        String finalPercentage = saved.getPercentage().toString();
        boolean finalPassed = saved.isPassed();

        schedulePostCommit(() -> emailService.sendEmail(
                studentEmail,
                "Quiz Result: " + quizTitle,
                templateService.quizResultEmail(
                        studentFirstName,
                        quizTitle,
                        finalScore,
                        finalTotalMarks,
                        finalPercentage,
                        finalPassed
                )
        ));

        return mapToSubmissionResponse(saved, true);
    }

    @Transactional(readOnly = true)
    public SubmissionResponse getMyResult(Long quizId) {
        User student = courseAccessHelper.getCurrentUser();
        if (!quizRepository.existsById(quizId)) {
            throw new ResourceNotFoundException("Quiz not found");
        }
        Submission submission = submissionRepository.findByStudentIdAndQuizId(student.getId(), quizId)
                .orElseThrow(() -> new ResourceNotFoundException("No submission found for this quiz"));
        return mapToSubmissionResponse(submission, true);
    }

    @Transactional(readOnly = true)
    public PageResponse<SubmissionResponse> getQuizResults(Long quizId, int page, int size) {
        User currentUser = courseAccessHelper.getCurrentUser();
        Quiz quiz = findQuizWithCourse(quizId);
        courseAccessHelper.assertCanManageCourse(quiz.getCourse(), currentUser);

        Pageable pageable = PageRequest.of(page, size, Sort.by("submittedAt").descending());
        Page<SubmissionResponse> results = submissionRepository.findByQuizId(quizId, pageable)
                .map(s -> mapToSubmissionResponse(s, false));
        return PageResponse.from(results);
    }

    private void applyQuestions(Quiz quiz, List<QuestionRequest> questionRequests) {
        quiz.getQuestions().clear();
        int totalMarks = 0;

        for (int i = 0; i < questionRequests.size(); i++) {
            QuestionRequest qReq = questionRequests.get(i);
            long correctCount = qReq.getOptions().stream().filter(OptionRequest::isCorrect).count();
            if (correctCount != 1) {
                throw new BusinessValidationException(
                        "Question " + (i + 1) + " must have exactly one correct answer"
                );
            }

            totalMarks += qReq.getMarks();
            Question question = Question.builder()
                    .quiz(quiz)
                    .questionText(qReq.getQuestionText().trim())
                    .marks(qReq.getMarks())
                    .position(i)
                    .build();

            List<Option> options = qReq.getOptions().stream()
                    .map(oReq -> Option.builder()
                            .question(question)
                            .optionText(oReq.getOptionText().trim())
                            .correct(oReq.isCorrect())
                            .build())
                    .collect(Collectors.toList());

            question.setOptions(options);
            quiz.getQuestions().add(question);
        }

        quiz.setTotalMarks(totalMarks);
    }

    private Course findCourse(Long courseId) {
        return courseRepository.findById(courseId)
                .orElseThrow(() -> new ResourceNotFoundException("Course not found"));
    }

    private Quiz findQuizWithCourse(Long quizId) {
        return quizRepository.findWithCourseById(quizId)
                .orElseThrow(() -> new ResourceNotFoundException("Quiz not found"));
    }

    private void assertLearnerOrManagerAccess(Course course, User user) {
        if (courseAccessHelper.canManageCourse(course, user)) {
            return;
        }
        assertStudentCourseAccess(course, user);
    }

    private void assertStudentCourseAccess(Course course, User user) {
        if (course.getStatus() != CourseStatus.PUBLISHED) {
            throw new ResourceNotFoundException("Course not found");
        }
        boolean enrolled = enrollmentRepository.existsByStudentIdAndCourseIdAndStatusNot(
                user.getId(), course.getId(), EnrollmentStatus.DROPPED);
        if (!enrolled) {
            throw new ForbiddenOperationException("You must have an active enrollment in this course to access quizzes");
        }
    }

    private QuizResponse mapToResponse(Quiz quiz, boolean showCorrectAnswers, boolean includeQuestions) {
        List<QuestionResponse> questionResponses = null;
        if (includeQuestions) {
            questionResponses = quiz.getQuestions().stream()
                    .map(q -> QuestionResponse.builder()
                            .id(q.getId())
                            .questionText(q.getQuestionText())
                            .marks(q.getMarks())
                            .position(q.getPosition())
                            .options(q.getOptions().stream()
                                    .map(o -> OptionResponse.builder()
                                            .id(o.getId())
                                            .optionText(o.getOptionText())
                                            .correct(showCorrectAnswers ? o.isCorrect() : null)
                                            .build())
                                    .toList())
                            .build())
                    .toList();
        }

        return QuizResponse.builder()
                .id(quiz.getId())
                .courseId(quiz.getCourse().getId())
                .courseTitle(quiz.getCourse().getTitle())
                .title(quiz.getTitle())
                .description(quiz.getDescription())
                .passingScore(quiz.getPassingScore())
                .timeLimit(quiz.getTimeLimit())
                .totalMarks(quiz.getTotalMarks())
                .published(quiz.isPublished())
                .questionCount(quiz.getQuestions().size())
                .createdAt(quiz.getCreatedAt())
                .updatedAt(quiz.getUpdatedAt())
                .questions(questionResponses)
                .build();
    }

    private SubmissionResponse mapToSubmissionResponse(Submission s, boolean includeBreakdown) {
        List<SubmissionAnswerResponse> breakdown = null;
        if (includeBreakdown) {
            breakdown = s.getAnswers().stream()
                    .map(ans -> {
                        Question question = ans.getQuestion();
                        Option selected = ans.getSelectedOption();
                        Option correctOption = question.getOptions().stream()
                                .filter(Option::isCorrect)
                                .findFirst()
                                .orElse(null);

                        return SubmissionAnswerResponse.builder()
                                .questionId(question.getId())
                                .questionText(question.getQuestionText())
                                .marks(question.getMarks())
                                .selectedOptionId(selected != null ? selected.getId() : null)
                                .selectedOptionText(selected != null ? selected.getOptionText() : null)
                                .correctOptionId(correctOption != null ? correctOption.getId() : null)
                                .correctOptionText(correctOption != null ? correctOption.getOptionText() : null)
                                .correct(ans.isCorrect())
                                .build();
                    })
                    .toList();
        }

        User student = s.getStudent();
        return SubmissionResponse.builder()
                .id(s.getId())
                .quizId(s.getQuiz().getId())
                .quizTitle(s.getQuiz().getTitle())
                .studentId(student.getId())
                .studentName((student.getFirstName() + " " + student.getLastName()).trim())
                .studentEmail(student.getEmail())
                .score(s.getScore())
                .totalMarks(s.getTotalMarks())
                .totalQuestions(s.getTotalQuestions())
                .attempted(s.getAttempted())
                .percentage(s.getPercentage())
                .passed(s.isPassed())
                .submittedAt(s.getSubmittedAt())
                .answers(breakdown)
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
