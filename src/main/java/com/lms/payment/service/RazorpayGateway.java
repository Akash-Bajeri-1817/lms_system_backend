package com.lms.payment.service;

import com.lms.exception.BusinessValidationException;
import com.lms.exception.ExternalServiceException;
import com.razorpay.Order;
import com.razorpay.Payment;
import com.razorpay.RazorpayClient;
import com.razorpay.RazorpayException;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Encapsulates Razorpay order creation, constant-time HMAC-SHA256 verification, webhooks, and order reconciliation.
 */
@Slf4j
@Component
public class RazorpayGateway {

    @Value("${razorpay.key-id:}")
    private String keyId;

    @Value("${razorpay.key-secret:}")
    private String keySecret;

    @Value("${razorpay.webhook-secret:}")
    private String webhookSecret = "";

    public String getKeyId() {
        ensureConfigured();
        return keyId;
    }

    public String createOrder(BigDecimal amount, String currency, String receipt) {
        ensureConfigured();
        try {
            RazorpayClient client = new RazorpayClient(keyId, keySecret);
            long amountInPaise = amount
                    .multiply(BigDecimal.valueOf(100))
                    .setScale(0, RoundingMode.HALF_UP)
                    .longValueExact();

            JSONObject orderRequest = new JSONObject();
            orderRequest.put("amount", amountInPaise);
            orderRequest.put("currency", currency);
            orderRequest.put("receipt", receipt);

            Order order = client.orders.create(orderRequest);
            return order.get("id");
        } catch (RazorpayException e) {
            log.error("Razorpay order creation failed: {}", e.getMessage());
            throw new ExternalServiceException("Payment initiation failed: " + e.getMessage(), e);
        }
    }

    public boolean verifyPaymentSignature(String orderId, String paymentId, String signature) {
        ensureConfigured();
        return verifyHmacSha256(orderId + "|" + paymentId, keySecret, signature);
    }

    public boolean verifyWebhookSignature(String rawPayload, String signature) {
        if (webhookSecret == null || webhookSecret.isBlank()) {
            throw new BusinessValidationException(
                    "Razorpay webhook secret is not configured. Set RAZORPAY_WEBHOOK_SECRET in .env"
            );
        }
        return rawPayload != null && verifyHmacSha256(rawPayload, webhookSecret, signature);
    }

    public Optional<String> findCapturedPaymentIdForOrder(String orderId) {
        ensureConfigured();
        try {
            RazorpayClient client = new RazorpayClient(keyId, keySecret);
            List<Payment> payments = client.orders.fetchPayments(orderId);
            if (payments == null) {
                return Optional.empty();
            }
            for (Payment payment : payments) {
                Object status = payment.get("status");
                if (status != null && "captured".equalsIgnoreCase(status.toString())) {
                    Object paymentId = payment.get("id");
                    if (paymentId != null && !paymentId.toString().isBlank()) {
                        return Optional.of(paymentId.toString());
                    }
                }
            }
            return Optional.empty();
        } catch (RazorpayException e) {
            log.error("Razorpay payment fetch failed for order {}: {}", orderId, e.getMessage());
            throw new ExternalServiceException("Failed to fetch payment status from Razorpay", e);
        }
    }

    private boolean verifyHmacSha256(String payload, String secret, String signature) {
        if (signature == null || signature.isBlank()) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            SecretKeySpec secretKeySpec = new SecretKeySpec(
                    secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"
            );
            mac.init(secretKeySpec);
            byte[] hash = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            String expectedHex = HexFormat.of().formatHex(hash);

            return MessageDigest.isEqual(
                    expectedHex.getBytes(StandardCharsets.UTF_8),
                    signature.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8)
            );
        } catch (Exception e) {
            log.error("HMAC verification error: {}", e.getMessage());
            return false;
        }
    }

    private void ensureConfigured() {
        if (keyId == null || keyId.isBlank() || keySecret == null || keySecret.isBlank()) {
            throw new BusinessValidationException(
                    "Razorpay test keys are not configured. Set RAZORPAY_KEY_ID and RAZORPAY_KEY_SECRET in .env"
            );
        }
    }
}
