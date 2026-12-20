package com.lms.enrollment.controller;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lms.course.entity.Course;
import com.lms.course.entity.CourseStatus;
import com.lms.course.repository.CourseRepository;
import com.lms.notification.service.EmailService;
import com.lms.payment.entity.PaymentStatus;
import com.lms.payment.repository.PaymentRepository;
import com.lms.payment.service.RazorpayGateway;
import com.lms.search.repository.CourseSearchRepository;
import com.lms.user.entity.Role;
import com.lms.user.entity.User;
import com.lms.user.repository.UserRepository;
import com.lms.user.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class EnrollmentAndPaymentIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private CourseRepository courseRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JwtService jwtService;

    @MockitoBean private RazorpayGateway razorpayGateway;
    @MockitoBean private CourseSearchRepository courseSearchRepository;
    @MockitoBean private ElasticsearchClient elasticsearchClient;
    @MockitoBean private S3Client s3Client;
    @MockitoBean private S3Presigner s3Presigner;
    @MockitoBean private EmailService emailService;

    private String student1Token;
    private String student2Token;
    private String instructorToken;
    private Course freeCourse;
    private Course paidCourse;

    @BeforeEach
    void setUp() {
        User instructor = getOrCreate("ep-inst@lms.com", Role.INSTRUCTOR, "Inst");
        User student1 = getOrCreate("ep-student1@lms.com", Role.STUDENT, "StudOne");
        User student2 = getOrCreate("ep-student2@lms.com", Role.STUDENT, "StudTwo");

        instructorToken = jwtService.generateToken(instructor);
        student1Token = jwtService.generateToken(student1);
        student2Token = jwtService.generateToken(student2);

        freeCourse = courseRepository.findBySlug("ep-free-course").orElseGet(() ->
                courseRepository.save(Course.builder()
                        .title("EP Free Course")
                        .slug("ep-free-course")
                        .status(CourseStatus.PUBLISHED)
                        .price(BigDecimal.ZERO)
                        .instructor(instructor)
                        .build()));

        paidCourse = courseRepository.findBySlug("ep-paid-course").orElseGet(() ->
                courseRepository.save(Course.builder()
                        .title("EP Paid Course")
                        .slug("ep-paid-course")
                        .status(CourseStatus.PUBLISHED)
                        .price(BigDecimal.valueOf(799))
                        .instructor(instructor)
                        .build()));
    }

    private User getOrCreate(String email, Role role, String firstName) {
        return userRepository.findByEmailIgnoreCase(email).orElseGet(() ->
                userRepository.save(User.builder()
                        .email(email)
                        .password(passwordEncoder.encode("Password123!"))
                        .firstName(firstName)
                        .lastName("Tester")
                        .role(role)
                        .enabled(true)
                        .build()));
    }

    @Test
    void freeEnrollmentLifecycle_enrollCheckDropReactivateAndRoster() throws Exception {
        // 1. Enroll in free course
        mockMvc.perform(post("/api/enrollments/enroll/" + freeCourse.getId())
                        .header("Authorization", "Bearer " + student1Token))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));

        // 2. Duplicate enroll -> 409 Conflict
        mockMvc.perform(post("/api/enrollments/enroll/" + freeCourse.getId())
                        .header("Authorization", "Bearer " + student1Token))
                .andExpect(status().isConflict());

        // 3. Check enrollment & instructor roster
        mockMvc.perform(get("/api/enrollments/check/" + freeCourse.getId())
                        .header("Authorization", "Bearer " + student1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enrolled").value(true));

        mockMvc.perform(get("/api/enrollments/course/" + freeCourse.getId())
                        .header("Authorization", "Bearer " + instructorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].studentEmail").value("ep-student1@lms.com"));

        // 4. Drop course -> re-enroll reactivates
        mockMvc.perform(delete("/api/enrollments/drop/" + freeCourse.getId())
                        .header("Authorization", "Bearer " + student1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DROPPED"));

        mockMvc.perform(post("/api/enrollments/enroll/" + freeCourse.getId())
                        .header("Authorization", "Bearer " + student1Token))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));
    }

    @Test
    void paidEnrollmentLifecycle_reusePendingIdorFailureCommitAndVerifyIdempotency() throws Exception {
        when(razorpayGateway.getKeyId()).thenReturn("rzp_test_key");
        when(razorpayGateway.createOrder(any(), anyString(), anyString()))
                .thenReturn("order_test_001", "order_test_002");
        when(razorpayGateway.verifyPaymentSignature("order_test_001", "pay_bad", "bad_sig"))
                .thenReturn(false);
        when(razorpayGateway.verifyPaymentSignature("order_test_002", "pay_good", "good_sig"))
                .thenReturn(true);

        // 1. Direct free enrollment on paid course rejected
        mockMvc.perform(post("/api/enrollments/enroll/" + paidCourse.getId())
                        .header("Authorization", "Bearer " + student1Token))
                .andExpect(status().isBadRequest());

        // 2. Create order & verify calling again reuses same PENDING order
        mockMvc.perform(post("/api/payments/create-order")
                        .header("Authorization", "Bearer " + student1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("courseId", paidCourse.getId()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.razorpayOrderId").value("order_test_001"));

        mockMvc.perform(post("/api/payments/create-order")
                        .header("Authorization", "Bearer " + student1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("courseId", paidCourse.getId()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.razorpayOrderId").value("order_test_001"));

        // 3. Another student cannot verify Student 1's order (403 Forbidden)
        mockMvc.perform(post("/api/payments/verify")
                        .header("Authorization", "Bearer " + student2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "razorpayOrderId", "order_test_001",
                                "razorpayPaymentId", "pay_bad",
                                "razorpaySignature", "bad_sig"
                        ))))
                .andExpect(status().isForbidden());

        // 4. Invalid signature commits FAILED status in DB (noRollbackFor works)
        mockMvc.perform(post("/api/payments/verify")
                        .header("Authorization", "Bearer " + student1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "razorpayOrderId", "order_test_001",
                                "razorpayPaymentId", "pay_bad",
                                "razorpaySignature", "bad_sig"
                        ))))
                .andExpect(status().isBadRequest());

        assertThat(paymentRepository.findByRazorpayOrderId("order_test_001").orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.FAILED);

        // 5. Create fresh order -> verify with valid signature -> enrolled & idempotent retry
        mockMvc.perform(post("/api/payments/create-order")
                        .header("Authorization", "Bearer " + student1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("courseId", paidCourse.getId()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.razorpayOrderId").value("order_test_002"));

        String verifyBody = objectMapper.writeValueAsString(Map.of(
                "razorpayOrderId", "order_test_002",
                "razorpayPaymentId", "pay_good",
                "razorpaySignature", "good_sig"
        ));

        mockMvc.perform(post("/api/payments/verify")
                        .header("Authorization", "Bearer " + student1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(verifyBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUCCESS"));

        mockMvc.perform(post("/api/payments/verify")
                        .header("Authorization", "Bearer " + student1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(verifyBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUCCESS"));

        mockMvc.perform(get("/api/enrollments/check/" + paidCourse.getId())
                        .header("Authorization", "Bearer " + student1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enrolled").value(true));

        mockMvc.perform(get("/api/payments/course/" + paidCourse.getId())
                        .header("Authorization", "Bearer " + instructorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2));
    }

    @Test
    void webhookAndReconcile_unlockEnrollmentWithoutDirectVerifyCall() throws Exception {
        User instructor = userRepository.findByEmailIgnoreCase("ep-inst@lms.com").orElseThrow();
        Course webhookCourse = courseRepository.save(Course.builder()
                .title("EP Webhook Course")
                .slug("ep-webhook-course-" + System.currentTimeMillis())
                .status(CourseStatus.PUBLISHED)
                .price(BigDecimal.valueOf(499))
                .instructor(instructor)
                .build());

        when(razorpayGateway.getKeyId()).thenReturn("rzp_test_key");
        when(razorpayGateway.createOrder(any(), anyString(), anyString()))
                .thenReturn("order_wh_int_001");
        when(razorpayGateway.verifyWebhookSignature(anyString(), eq("valid_wh_sig")))
                .thenReturn(true);
        when(razorpayGateway.verifyWebhookSignature(anyString(), eq("invalid_wh_sig")))
                .thenReturn(false);

        mockMvc.perform(post("/api/payments/create-order")
                        .header("Authorization", "Bearer " + student2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("courseId", webhookCourse.getId()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.razorpayOrderId").value("order_wh_int_001"));

        String wrongAmountPayload = """
                {
                  "event": "payment.captured",
                  "payload": {
                    "payment": {
                      "entity": {
                        "id": "pay_wh_int_1",
                        "order_id": "order_wh_int_001",
                        "amount": 100
                      }
                    }
                  }
                }
                """;

        String webhookPayload = """
                {
                  "event": "payment.captured",
                  "payload": {
                    "payment": {
                      "entity": {
                        "id": "pay_wh_int_1",
                        "order_id": "order_wh_int_001",
                        "amount": 49900
                      }
                    }
                  }
                }
                """;

        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Razorpay-Signature", "invalid_wh_sig")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(webhookPayload))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Razorpay-Signature", "valid_wh_sig")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(wrongAmountPayload))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Razorpay-Signature", "valid_wh_sig")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(webhookPayload))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/payments/orders/order_wh_int_001/reconcile")
                        .header("Authorization", "Bearer " + student2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUCCESS"));

        mockMvc.perform(get("/api/enrollments/check/" + webhookCourse.getId())
                        .header("Authorization", "Bearer " + student2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enrolled").value(true));
    }
}
