package com.lms.payment.service;

import com.lms.common.PageResponse;
import com.lms.course.entity.Course;
import com.lms.course.entity.CourseStatus;
import com.lms.course.repository.CourseRepository;
import com.lms.course.service.CourseAccessHelper;
import com.lms.enrollment.entity.EnrollmentStatus;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.enrollment.service.EnrollmentService;
import com.lms.exception.BusinessValidationException;
import com.lms.exception.ConflictException;
import com.lms.exception.ForbiddenOperationException;
import com.lms.exception.ResourceNotFoundException;
import com.lms.notification.service.EmailService;
import com.lms.notification.service.EmailTemplateService;
import com.lms.payment.dto.CreateOrderRequest;
import com.lms.payment.dto.CreateOrderResponse;
import com.lms.payment.dto.PaymentResponse;
import com.lms.payment.dto.VerifyPaymentRequest;
import com.lms.payment.entity.Payment;
import com.lms.payment.entity.PaymentStatus;
import com.lms.payment.repository.PaymentRepository;
import com.lms.user.entity.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * Handles Razorpay order creation (reusing open pending orders), signature verification, and enrollment unlocking.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentService {

    private final PaymentRepository paymentRepository;
    private final CourseRepository courseRepository;
    private final EnrollmentRepository enrollmentRepository;
    private final EnrollmentService enrollmentService;
    private final CourseAccessHelper courseAccessHelper;
    private final RazorpayGateway razorpayGateway;
    private final EmailService emailService;
    private final EmailTemplateService templateService;

    @Value("${razorpay.currency:INR}")
    private String currency = "INR";

    @Transactional
    public CreateOrderResponse createOrder(CreateOrderRequest request) {
        User student = courseAccessHelper.getCurrentUser();
        Course course = courseRepository.findById(request.getCourseId())
                .orElseThrow(() -> new ResourceNotFoundException("Course not found"));

        if (course.getStatus() != CourseStatus.PUBLISHED) {
            throw new BusinessValidationException("Course is not available for purchase");
        }

        if (course.getPrice().compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessValidationException("This is a free course. Please enroll directly.");
        }

        boolean alreadyActive = enrollmentRepository
                .findByStudentIdAndCourseId(student.getId(), course.getId())
                .map(e -> e.getStatus() != EnrollmentStatus.DROPPED)
                .orElse(false);
        if (alreadyActive) {
            throw new ConflictException("You are already enrolled in this course");
        }

        Optional<Payment> pendingOpt = paymentRepository
                .findFirstByStudentIdAndCourseIdAndStatusOrderByCreatedAtDesc(
                        student.getId(), course.getId(), PaymentStatus.PENDING);

        if (pendingOpt.isPresent()) {
            Payment pending = pendingOpt.get();
            if (pending.getAmount().compareTo(course.getPrice()) == 0
                    && pending.getCurrency().equalsIgnoreCase(currency)) {
                log.info("Reusing existing pending order {} for student {} course {}",
                        pending.getRazorpayOrderId(), student.getEmail(), course.getId());
                return buildOrderResponse(pending.getRazorpayOrderId(), course, student);
            }
            pending.setStatus(PaymentStatus.FAILED);
            paymentRepository.save(pending);
        }

        String receipt = "lms_" + student.getId() + "_" + course.getId() + "_" + System.currentTimeMillis();
        String razorpayOrderId = razorpayGateway.createOrder(course.getPrice(), currency, receipt);

        Payment payment = Payment.builder()
                .student(student)
                .course(course)
                .razorpayOrderId(razorpayOrderId)
                .amount(course.getPrice())
                .currency(currency)
                .status(PaymentStatus.PENDING)
                .build();

        paymentRepository.save(payment);
        log.info("Payment order created: {} for student: {} course: {}",
                razorpayOrderId, student.getEmail(), course.getTitle());

        return buildOrderResponse(razorpayOrderId, course, student);
    }

    @Transactional(noRollbackFor = BusinessValidationException.class)
    public PaymentResponse verifyAndEnroll(VerifyPaymentRequest request) {
        User currentStudent = courseAccessHelper.getCurrentUser();
        String orderId = request.getRazorpayOrderId().trim();
        String paymentId = request.getRazorpayPaymentId().trim();
        String signature = request.getRazorpaySignature().trim();

        Payment payment = paymentRepository.findByRazorpayOrderId(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment record not found"));

        if (!payment.getStudent().getId().equals(currentStudent.getId())) {
            throw new ForbiddenOperationException("You do not have permission to verify this payment");
        }

        if (payment.getStatus() == PaymentStatus.SUCCESS) {
            enrollmentService.activatePaidEnrollment(currentStudent, payment.getCourse());
            return mapToResponse(payment);
        }

        if (payment.getStatus() != PaymentStatus.PENDING) {
            throw new ConflictException("Payment is already finalized with status: " + payment.getStatus());
        }

        boolean signatureValid = razorpayGateway.verifyPaymentSignature(orderId, paymentId, signature);
        if (!signatureValid) {
            payment.setStatus(PaymentStatus.FAILED);
            paymentRepository.save(payment);
            throw new BusinessValidationException("Payment verification failed — invalid signature");
        }

        payment.setRazorpayPaymentId(paymentId);
        payment.setRazorpaySignature(signature);
        payment.setStatus(PaymentStatus.SUCCESS);
        Payment saved = paymentRepository.save(payment);

        enrollmentService.activatePaidEnrollment(currentStudent, payment.getCourse());

        log.info("Payment verified and enrollment unlocked for student: {} course: {}",
                currentStudent.getEmail(), payment.getCourse().getTitle());

        schedulePostCommit(() -> emailService.sendEmail(
                currentStudent.getEmail(),
                "Payment Successful — " + payment.getCourse().getTitle(),
                templateService.paymentSuccessEmail(
                        currentStudent.getFirstName(),
                        payment.getCourse().getTitle(),
                        payment.getAmount().toString(),
                        payment.getRazorpayOrderId()
                )
        ));

        return mapToResponse(saved);
    }

    @Transactional(readOnly = true)
    public PageResponse<PaymentResponse> getMyPayments(int page, int size) {
        User student = courseAccessHelper.getCurrentUser();
        Pageable pageable = PageRequest.of(page, size, Sort.by("createdAt").descending());
        return PageResponse.from(
                paymentRepository.findByStudentId(student.getId(), pageable).map(this::mapToResponse)
        );
    }

    @Transactional(readOnly = true)
    public PageResponse<PaymentResponse> getCoursePayments(Long courseId, int page, int size) {
        User currentUser = courseAccessHelper.getCurrentUser();
        Course course = courseRepository.findById(courseId)
                .orElseThrow(() -> new ResourceNotFoundException("Course not found"));
        courseAccessHelper.assertCanManageCourse(course, currentUser);

        Pageable pageable = PageRequest.of(page, size, Sort.by("createdAt").descending());
        return PageResponse.from(
                paymentRepository.findByCourseId(courseId, pageable).map(this::mapToResponse)
        );
    }

    private CreateOrderResponse buildOrderResponse(String razorpayOrderId, Course course, User student) {
        return CreateOrderResponse.builder()
                .razorpayOrderId(razorpayOrderId)
                .keyId(razorpayGateway.getKeyId())
                .amount(course.getPrice())
                .currency(currency)
                .courseId(course.getId())
                .courseTitle(course.getTitle())
                .studentEmail(student.getEmail())
                .build();
    }

    private PaymentResponse mapToResponse(Payment p) {
        return PaymentResponse.builder()
                .id(p.getId())
                .courseId(p.getCourse().getId())
                .courseTitle(p.getCourse().getTitle())
                .studentEmail(p.getStudent().getEmail())
                .amount(p.getAmount())
                .currency(p.getCurrency())
                .status(p.getStatus())
                .razorpayOrderId(p.getRazorpayOrderId())
                .razorpayPaymentId(p.getRazorpayPaymentId())
                .createdAt(p.getCreatedAt())
                .updatedAt(p.getUpdatedAt())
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
