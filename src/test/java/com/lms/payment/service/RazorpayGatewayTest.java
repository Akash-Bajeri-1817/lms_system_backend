package com.lms.payment.service;

import com.lms.exception.BusinessValidationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RazorpayGatewayTest {

    private RazorpayGateway gateway;

    @BeforeEach
    void setUp() {
        gateway = new RazorpayGateway();
    }

    @Test
    void createOrder_whenKeysMissing_throwsBusinessValidation() {
        ReflectionTestUtils.setField(gateway, "keyId", "");
        ReflectionTestUtils.setField(gateway, "keySecret", "");

        assertThatThrownBy(() -> gateway.createOrder(BigDecimal.valueOf(499), "INR", "rcpt_1"))
                .isInstanceOf(BusinessValidationException.class)
                .hasMessageContaining("RAZORPAY_KEY_ID");
    }

    @Test
    void verifyPaymentSignature_validatesConstantTimeHmac() throws Exception {
        String secret = "rzp_test_secret_12345";
        ReflectionTestUtils.setField(gateway, "keyId", "rzp_test_key");
        ReflectionTestUtils.setField(gateway, "keySecret", secret);

        String orderId = "order_Test123";
        String paymentId = "pay_Test456";
        String payload = orderId + "|" + paymentId;

        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String expectedSig = HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));

        assertThat(gateway.verifyPaymentSignature(orderId, paymentId, expectedSig)).isTrue();
        assertThat(gateway.verifyPaymentSignature(orderId, paymentId, expectedSig.toUpperCase())).isTrue();
        assertThat(gateway.verifyPaymentSignature(orderId, paymentId, "tampered_sig")).isFalse();
        assertThat(gateway.verifyPaymentSignature(orderId, paymentId, "")).isFalse();
    }

    @Test
    void verifyWebhookSignature_validatesPayloadAgainstWebhookSecret() throws Exception {
        String webhookSecret = "whsec_test_98765";
        ReflectionTestUtils.setField(gateway, "webhookSecret", webhookSecret);

        String body = "{\"event\":\"payment.captured\"}";
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String expectedSig = HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));

        assertThat(gateway.verifyWebhookSignature(body, expectedSig)).isTrue();
        assertThat(gateway.verifyWebhookSignature(body, "wrong")).isFalse();

        ReflectionTestUtils.setField(gateway, "webhookSecret", "");
        assertThatThrownBy(() -> gateway.verifyWebhookSignature(body, expectedSig))
                .isInstanceOf(BusinessValidationException.class)
                .hasMessageContaining("RAZORPAY_WEBHOOK_SECRET");
    }
}
