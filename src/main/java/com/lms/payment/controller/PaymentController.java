package com.lms.payment.controller;

import com.lms.common.ApiResponse;
import com.lms.common.PageResponse;
import com.lms.payment.dto.CreateOrderRequest;
import com.lms.payment.dto.CreateOrderResponse;
import com.lms.payment.dto.PaymentResponse;
import com.lms.payment.dto.VerifyPaymentRequest;
import com.lms.payment.service.PaymentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/payments")
@RequiredArgsConstructor
@Tag(name = "Payments", description = "Razorpay payment order creation, verification, and history")
public class PaymentController {

    private final PaymentService paymentService;

    @Operation(summary = "Create or reuse a Razorpay order for a paid course")
    @PostMapping("/create-order")
    @PreAuthorize("hasRole('STUDENT')")
    public ResponseEntity<ApiResponse<CreateOrderResponse>> createOrder(
            @RequestBody @Valid CreateOrderRequest request) {
        return ResponseEntity.ok(
                ApiResponse.success(paymentService.createOrder(request), "Order created successfully")
        );
    }

    @Operation(summary = "Verify Razorpay payment signature and unlock enrollment")
    @PostMapping("/verify")
    @PreAuthorize("hasRole('STUDENT')")
    public ResponseEntity<ApiResponse<PaymentResponse>> verifyPayment(
            @RequestBody @Valid VerifyPaymentRequest request) {
        return ResponseEntity.ok(
                ApiResponse.success(
                        paymentService.verifyAndEnroll(request),
                        "Payment verified — enrollment unlocked!"
                )
        );
    }

    @Operation(summary = "Reconcile a pending Razorpay order against Razorpay Orders API")
    @PostMapping("/orders/{orderId}/reconcile")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<PaymentResponse>> reconcileOrder(@PathVariable String orderId) {
        return ResponseEntity.ok(
                ApiResponse.success(paymentService.reconcileOrder(orderId), "Order status reconciled")
        );
    }

    @Operation(summary = "Process signed Razorpay webhook notifications")
    @PostMapping("/webhook")
    public ResponseEntity<ApiResponse<Void>> handleWebhook(
            @RequestBody String rawPayload,
            @RequestHeader(value = "X-Razorpay-Signature", required = false) String signature) {
        paymentService.handleWebhook(rawPayload, signature);
        return ResponseEntity.ok(ApiResponse.success(null, "Webhook processed"));
    }

    @Operation(summary = "Get current student's paginated payment history")
    @GetMapping("/my")
    @PreAuthorize("hasRole('STUDENT')")
    public ResponseEntity<ApiResponse<PageResponse<PaymentResponse>>> getMyPayments(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ResponseEntity.ok(
                ApiResponse.success(paymentService.getMyPayments(page, size), "Payments retrieved")
        );
    }

    @Operation(summary = "Get paginated payments for a course (owner instructor or admin)")
    @GetMapping("/course/{courseId}")
    @PreAuthorize("hasAnyRole('INSTRUCTOR', 'ADMIN')")
    public ResponseEntity<ApiResponse<PageResponse<PaymentResponse>>> getCoursePayments(
            @PathVariable Long courseId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ResponseEntity.ok(
                ApiResponse.success(paymentService.getCoursePayments(courseId, page, size), "Course payments retrieved")
        );
    }
}
