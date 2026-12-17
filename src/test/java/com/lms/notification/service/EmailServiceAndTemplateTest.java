package com.lms.notification.service;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class EmailServiceAndTemplateTest {

    @Mock
    private JavaMailSender mailSender;

    @InjectMocks
    private EmailService emailService;

    private EmailTemplateService templateService;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(emailService, "fromEmail", "noreply@lms.local");
        ReflectionTestUtils.setField(emailService, "fromName", "LMS Platform");

        templateService = new EmailTemplateService();
        ReflectionTestUtils.setField(templateService, "baseUrl", "https://lms.example.com/");
    }

    @Test
    void sendEmail_skipsBlankRecipientsAndSendsValidMimeMessage() {
        emailService.sendEmail(" ", "Subject", "<p>Body</p>");
        verify(mailSender, never()).createMimeMessage();

        MimeMessage mimeMessage = new MimeMessage(Session.getInstance(new Properties()));
        when(mailSender.createMimeMessage()).thenReturn(mimeMessage);

        emailService.sendEmail("learner@lms.local", "Welcome", "<p>Hello</p>");
        verify(mailSender).send(mimeMessage);
    }

    @Test
    void templates_escapeHtmlAndUseConfiguredBaseUrl() {
        String certHtml = templateService.certificateEmail(
                "<script>alert(1)</script>",
                "Java & Spring <b>Pro</b>",
                "LMS-2026-AB12"
        );

        assertThat(certHtml)
                .doesNotContain("<script>alert(1)</script>")
                .contains("&lt;script&gt;alert(1)&lt;/script&gt;")
                .contains("Java &amp; Spring &lt;b&gt;Pro&lt;/b&gt;")
                .contains("https://lms.example.com/api/progress/certificates/verify/LMS-2026-AB12");

        String quizHtml = templateService.quizResultEmail(
                "<b>Alex</b>", "<img src=x>", 8, 10, "80.00", true);
        assertThat(quizHtml)
                .contains("&lt;b&gt;Alex&lt;/b&gt;")
                .contains("&lt;img src=x&gt;");
    }
}
