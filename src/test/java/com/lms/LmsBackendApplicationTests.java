package com.lms;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.lms.search.repository.CourseSearchRepository;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

@SpringBootTest
@ActiveProfiles("test")
class LmsBackendApplicationTests {

    @MockitoBean
    private CourseSearchRepository courseSearchRepository;

    @MockitoBean
    private ElasticsearchClient elasticsearchClient;

    @MockitoBean
    private S3Client s3Client;

    @MockitoBean
    private S3Presigner s3Presigner;

    @Test
    void contextLoads() {
        // Verifies Spring context, Flyway V1-V11 migrations, and Hibernate schema validation succeed.
    }
}
