package com.lms.progress.service;

import com.lms.course.entity.Course;
import com.lms.progress.entity.Certificate;
import com.lms.user.entity.User;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class CertificatePdfServiceTest {

    @Test
    void generateCertificate_producesValidPdfBytes() throws Exception {
        CertificatePdfService service = new CertificatePdfService();
        ReflectionTestUtils.setField(service, "baseUrl", "http://localhost:8080");

        User student = User.builder()
                .firstName("Akash")
                .lastName("Sharma")
                .email("akash@example.com")
                .build();

        Course course = Course.builder()
                .title("Spring Boot Microservices")
                .build();

        Certificate certificate = Certificate.builder()
                .student(student)
                .course(course)
                .certificateNumber("LMS-2026-00001")
                .issuedAt(LocalDateTime.of(2026, 12, 1, 10, 0))
                .build();

        byte[] pdf = service.generateCertificate(certificate);

        assertThat(pdf).isNotNull();
        assertThat(pdf.length).isGreaterThan(1000);
        assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
    }

    @Test
    void generateCertificate_handlesNullIssuedAt() throws Exception {
        CertificatePdfService service = new CertificatePdfService();
        ReflectionTestUtils.setField(service, "baseUrl", "http://localhost:8080");

        Certificate certificate = Certificate.builder()
                .student(User.builder().firstName("Jane").lastName("Doe").build())
                .course(Course.builder().title("Java 21").build())
                .certificateNumber("LMS-2026-00002")
                .issuedAt(null)
                .build();

        byte[] pdf = service.generateCertificate(certificate);

        assertThat(pdf).isNotEmpty();
        assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
    }
}
