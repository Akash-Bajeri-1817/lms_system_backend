package com.lms.payment.service;

import com.lms.course.entity.Course;
import com.lms.course.entity.CourseStatus;
import com.lms.course.repository.CourseRepository;
import com.lms.course.service.CourseAccessHelper;
import com.lms.enrollment.entity.Enrollment;
import com.lms.enrollment.entity.EnrollmentStatus;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.enrollment.service.EnrollmentService;
import com.lms.exception.BusinessValidationException;
import com.lms.exception.ConflictException;
import com.lms.exception.ForbiddenOperationException;
import com.lms.notification.service.EmailService;
import com.lms.notification.service.EmailTemplateService;
import com.lms.payment.dto.CreateOrderRequest;
import com.lms.payment.dto.CreateOrderResponse;
import com.lms.payment.dto.PaymentResponse;
import com.lms.payment.dto.VerifyPaymentRequest;
import com.lms.payment.entity.Payment;
import com.lms.payment.entity.PaymentStatus;
import com.lms.payment.repository.PaymentRepository;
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

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    @Mock private PaymentRepository paymentRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private EnrollmentRepository enrollmentRepository;
    @Mock private EnrollmentService enrollmentService;
    @Mock private UserRepository userRepository;
    @Mock private RazorpayGateway razorpayGateway;
    @Mock private EmailService emailService;

    private PaymentService paymentService;
    private User student;
    private User otherStudent;
    private Course paidCourse;

    @BeforeEach
    void setUp() {
        CourseAccessHelper accessHelper = new CourseAccessHelper(
                new com.lms.user.service.CurrentUserService(userRepository), enrollmentRepository);
        paymentService = new PaymentService(
                paymentRepository,
                courseRepository,
                enrollmentRepository,
                enrollmentService,
                accessHelper,
                razorpayGateway,
                emailService,
                new EmailTemplateService()
        );

        User instructor = User.builder().id(1L).email("inst@lms.com").firstName("Alice").lastName("Dev").role(Role.INSTRUCTOR).enabled(true).build();
        student = User.builder().id(10L).email("student@lms.com").firstName("Riya").lastName("Learner").role(Role.STUDENT).enabled(true).build();
        otherStudent = User.builder().id(20L).email("other@lms.com").firstName("Sam").lastName("Learner").role(Role.STUDENT).enabled(true).build();

        paidCourse = Course.builder()
                .id(200L)
                .title("Spring Security Mastery")
                .slug("spring-security-mastery")
                .status(CourseStatus.PUBLISHED)
                .price(BigDecimal.valueOf(999))
                .instructor(instructor)
                .build();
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
    void createOrder_freeCourse_throwsBusinessValidation() {
        authenticateAs(student);
        paidCourse.setPrice(BigDecimal.ZERO);
        when(courseRepository.findById(200L)).thenReturn(Optional.of(paidCourse));

        CreateOrderRequest req = new CreateOrderRequest();
        req.setCourseId(200L);

        assertThatThrownBy(() -> paymentService.createOrder(req))
                .isInstanceOf(BusinessValidationException.class);
    }

    @Test
    void createOrder_reusesMatchingPendingOrder() {
        authenticateAs(student);
        Payment existingPending = Payment.builder()
                .id(1L)
                .student(student)
                .course(paidCourse)
                .razorpayOrderId("order_existing_123")
                .amount(BigDecimal.valueOf(999))
                .currency("INR")
                .status(PaymentStatus.PENDING)
                .build();

        when(courseRepository.findById(200L)).thenReturn(Optional.of(paidCourse));
        when(enrollmentRepository.findByStudentIdAndCourseId(10L, 200L)).thenReturn(Optional.empty());
        when(paymentRepository.findFirstByStudentIdAndCourseIdAndStatusOrderByCreatedAtDesc(
                10L, 200L, PaymentStatus.PENDING)).thenReturn(Optional.of(existingPending));
        when(razorpayGateway.getKeyId()).thenReturn("rzp_test_123");

        CreateOrderRequest req = new CreateOrderRequest();
        req.setCourseId(200L);
        CreateOrderResponse resp = paymentService.createOrder(req);

        assertThat(resp.getRazorpayOrderId()).isEqualTo("order_existing_123");
        verify(razorpayGateway, never()).createOrder(any(), any(), any());
    }

    @Test
    void createOrder_alreadyEnrolled_throwsConflict() {
        authenticateAs(student);
        when(courseRepository.findById(200L)).thenReturn(Optional.of(paidCourse));
        when(enrollmentRepository.findByStudentIdAndCourseId(10L, 200L))
                .thenReturn(Optional.of(Enrollment.builder().status(EnrollmentStatus.ACTIVE).build()));

        CreateOrderRequest req = new CreateOrderRequest();
        req.setCourseId(200L);

        assertThatThrownBy(() -> paymentService.createOrder(req))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void verifyAndEnroll_byDifferentStudent_throwsForbidden() {
        authenticateAs(otherStudent);
        Payment payment = Payment.builder()
                .id(1L).student(student).course(paidCourse)
                .razorpayOrderId("order_1").status(PaymentStatus.PENDING).build();
        when(paymentRepository.findByRazorpayOrderId("order_1")).thenReturn(Optional.of(payment));

        VerifyPaymentRequest req = new VerifyPaymentRequest();
        req.setRazorpayOrderId("order_1");
        req.setRazorpayPaymentId("pay_1");
        req.setRazorpaySignature("sig_1");

        assertThatThrownBy(() -> paymentService.verifyAndEnroll(req))
                .isInstanceOf(ForbiddenOperationException.class);
    }

    @Test
    void verifyAndEnroll_invalidSignature_marksFailedAndThrowsValidation() {
        authenticateAs(student);
        Payment payment = Payment.builder()
                .id(1L).student(student).course(paidCourse)
                .razorpayOrderId("order_1").amount(BigDecimal.valueOf(999)).currency("INR")
                .status(PaymentStatus.PENDING).build();

        when(paymentRepository.findByRazorpayOrderId("order_1")).thenReturn(Optional.of(payment));
        when(razorpayGateway.verifyPaymentSignature("order_1", "pay_1", "bad_sig")).thenReturn(false);

        VerifyPaymentRequest req = new VerifyPaymentRequest();
        req.setRazorpayOrderId("order_1");
        req.setRazorpayPaymentId("pay_1");
        req.setRazorpaySignature("bad_sig");

        assertThatThrownBy(() -> paymentService.verifyAndEnroll(req))
                .isInstanceOf(BusinessValidationException.class);

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
        verify(paymentRepository).save(payment);
        verifyNoInteractions(enrollmentService);
    }

    @Test
    void verifyAndEnroll_validSignature_unlocksEnrollmentAndSendsEmail() {
        authenticateAs(student);
        Payment payment = Payment.builder()
                .id(1L).student(student).course(paidCourse)
                .razorpayOrderId("order_1").amount(BigDecimal.valueOf(999)).currency("INR")
                .status(PaymentStatus.PENDING).build();

        when(paymentRepository.findByRazorpayOrderId("order_1")).thenReturn(Optional.of(payment));
        when(razorpayGateway.verifyPaymentSignature("order_1", "pay_1", "good_sig")).thenReturn(true);
        when(paymentRepository.save(payment)).thenReturn(payment);

        VerifyPaymentRequest req = new VerifyPaymentRequest();
        req.setRazorpayOrderId("order_1");
        req.setRazorpayPaymentId("pay_1");
        req.setRazorpaySignature("good_sig");

        PaymentResponse resp = paymentService.verifyAndEnroll(req);

        assertThat(resp.getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        verify(enrollmentService).activatePaidEnrollment(student, paidCourse);
        verify(emailService).sendEmail(eq("student@lms.com"), anyString(), anyString());
    }

    @Test
    void verifyAndEnroll_alreadySuccess_isIdempotent() {
        authenticateAs(student);
        Payment payment = Payment.builder()
                .id(1L).student(student).course(paidCourse)
                .razorpayOrderId("order_1").razorpayPaymentId("pay_1")
                .amount(BigDecimal.valueOf(999)).currency("INR")
                .status(PaymentStatus.SUCCESS).build();

        when(paymentRepository.findByRazorpayOrderId("order_1")).thenReturn(Optional.of(payment));

        VerifyPaymentRequest req = new VerifyPaymentRequest();
        req.setRazorpayOrderId("order_1");
        req.setRazorpayPaymentId("pay_1");
        req.setRazorpaySignature("good_sig");

        PaymentResponse resp = paymentService.verifyAndEnroll(req);

        assertThat(resp.getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        verify(razorpayGateway, never()).verifyPaymentSignature(any(), any(), any());
        verify(enrollmentService).activatePaidEnrollment(student, paidCourse);
    }

    @Test
    void handleWebhook_paymentCaptured_unlocksEnrollmentAndRejectsInvalidSignature() {
        Payment payment = Payment.builder()
                .id(1L).student(student).course(paidCourse)
                .razorpayOrderId("order_wh_1")
                .amount(BigDecimal.valueOf(999)).currency("INR")
                .status(PaymentStatus.PENDING).build();

        String payload = """
                {
                  "event": "payment.captured",
                  "payload": {
                    "payment": {
                      "entity": {
                        "id": "pay_wh_999",
                        "order_id": "order_wh_1",
                        "amount": 99900
                      }
                    }
                  }
                }
                """;

        when(razorpayGateway.verifyWebhookSignature(payload, "bad_wh_sig")).thenReturn(false);
        assertThatThrownBy(() -> paymentService.handleWebhook(payload, "bad_wh_sig"))
                .isInstanceOf(BusinessValidationException.class);

        when(razorpayGateway.verifyWebhookSignature(payload, "good_wh_sig")).thenReturn(true);
        when(paymentRepository.findByRazorpayOrderId("order_wh_1")).thenReturn(Optional.of(payment));
        when(paymentRepository.save(payment)).thenReturn(payment);

        paymentService.handleWebhook(payload, "good_wh_sig");

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(payment.getRazorpayPaymentId()).isEqualTo("pay_wh_999");
        verify(enrollmentService).activatePaidEnrollment(student, paidCourse);
        verify(emailService).sendEmail(eq("student@lms.com"), anyString(), anyString());
    }

    @Test
    void reconcileOrder_whenCapturedAtGateway_unlocksEnrollment() {
        authenticateAs(student);
        Payment payment = Payment.builder()
                .id(1L).student(student).course(paidCourse)
                .razorpayOrderId("order_rec_1")
                .amount(BigDecimal.valueOf(999)).currency("INR")
                .status(PaymentStatus.PENDING).build();

        when(paymentRepository.findByRazorpayOrderId("order_rec_1")).thenReturn(Optional.of(payment));
        when(razorpayGateway.findCapturedPaymentIdForOrder("order_rec_1")).thenReturn(Optional.of("pay_cap_77"));
        when(paymentRepository.save(payment)).thenReturn(payment);

        PaymentResponse response = paymentService.reconcileOrder("order_rec_1");

        assertThat(response.getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(response.getRazorpayPaymentId()).isEqualTo("pay_cap_77");
        verify(enrollmentService).activatePaidEnrollment(student, paidCourse);
    }
}
