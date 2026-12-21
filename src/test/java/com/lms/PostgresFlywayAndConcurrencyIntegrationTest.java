package com.lms;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.lms.admin.service.AdminService;
import com.lms.course.entity.Course;
import com.lms.course.entity.CourseStatus;
import com.lms.course.repository.CourseRepository;
import com.lms.enrollment.entity.Enrollment;
import com.lms.enrollment.entity.EnrollmentStatus;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.enrollment.service.EnrollmentService;
import com.lms.media.producer.VideoEventProducer;
import com.lms.notification.service.EmailService;
import com.lms.payment.service.RazorpayGateway;
import com.lms.search.repository.CourseSearchRepository;
import com.lms.user.entity.Role;
import com.lms.user.entity.User;
import com.lms.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies real PostgreSQL 16 Flyway V1-V16 migrations, analytics aggregations, and concurrent enrollment uniqueness.
 */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class PostgresFlywayAndConcurrencyIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16")
            .withDatabaseName("lms_tc_db")
            .withUsername("lms_tc_user")
            .withPassword("lms_tc_pass");

    @DynamicPropertySource
    static void registerPostgresProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private UserRepository userRepository;
    @Autowired private CourseRepository courseRepository;
    @Autowired private EnrollmentRepository enrollmentRepository;
    @Autowired private EnrollmentService enrollmentService;
    @Autowired private AdminService adminService;
    @Autowired private PasswordEncoder passwordEncoder;

    @MockitoBean private S3Client s3Client;
    @MockitoBean private S3Presigner s3Presigner;
    @MockitoBean private VideoEventProducer videoEventProducer;
    @MockitoBean private RazorpayGateway razorpayGateway;
    @MockitoBean private CourseSearchRepository courseSearchRepository;
    @MockitoBean private ElasticsearchClient elasticsearchClient;
    @MockitoBean private EmailService emailService;

    @Test
    void flywayV1ToV16_andConcurrentFreeEnrollmentConstraint_workOnRealPostgres16() throws Exception {
        Integer appliedMigrations = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE success = true",
                Integer.class
        );
        assertThat(appliedMigrations).isNotNull().isGreaterThanOrEqualTo(16);

        User instructor = userRepository.save(User.builder()
                .email("tc-inst@lms.local")
                .password(passwordEncoder.encode("Password123!"))
                .firstName("Postgres")
                .lastName("Instructor")
                .role(Role.INSTRUCTOR)
                .enabled(true)
                .build());

        User student = userRepository.save(User.builder()
                .email("tc-student@lms.local")
                .password(passwordEncoder.encode("Password123!"))
                .firstName("Postgres")
                .lastName("Student")
                .role(Role.STUDENT)
                .enabled(true)
                .build());

        Course freeCourse = courseRepository.save(Course.builder()
                .title("Postgres Concurrency Course")
                .slug("postgres-concurrency-course")
                .description("Verifies DB unique constraint under concurrent requests")
                .status(CourseStatus.PUBLISHED)
                .price(BigDecimal.ZERO)
                .instructor(instructor)
                .build());

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        Callable<Boolean> enrollAttempt = () -> {
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(student.getEmail(), null, student.getAuthorities()));
            try {
                ready.countDown();
                start.await();
                enrollmentService.enroll(freeCourse.getId());
                return true;
            } catch (Exception ex) {
                return false;
            } finally {
                SecurityContextHolder.clearContext();
            }
        };

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<Boolean> f1 = pool.submit(enrollAttempt);
            Future<Boolean> f2 = pool.submit(enrollAttempt);
            ready.await();
            start.countDown();

            int successes = (f1.get() ? 1 : 0) + (f2.get() ? 1 : 0);
            assertThat(successes).isEqualTo(1);
        }

        List<Enrollment> enrollments = enrollmentRepository.findAll().stream()
                .filter(e -> e.getStudent().getId().equals(student.getId())
                        && e.getCourse().getId().equals(freeCourse.getId()))
                .toList();
        assertThat(enrollments).hasSize(1);
        assertThat(enrollments.get(0).getStatus()).isEqualTo(EnrollmentStatus.ACTIVE);

        assertThat(adminService.getPlatformAnalytics().getTotalCourses()).isGreaterThanOrEqualTo(1L);
    }
}
