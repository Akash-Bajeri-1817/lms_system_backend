package com.lms.search.service;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import com.lms.course.entity.Course;
import com.lms.course.entity.CourseStatus;
import com.lms.course.repository.CourseRepository;
import com.lms.enrollment.entity.EnrollmentStatus;
import com.lms.enrollment.repository.EnrollmentRepository;
import com.lms.exception.BusinessValidationException;
import com.lms.exception.ExternalServiceException;
import com.lms.review.repository.ReviewRepository;
import com.lms.search.document.CourseDocument;
import com.lms.search.dto.SearchRequest;
import com.lms.search.repository.CourseSearchRepository;
import com.lms.user.entity.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SearchServiceTest {

    @Mock private CourseSearchRepository searchRepository;
    @Mock private ElasticsearchClient elasticsearchClient;
    @Mock private CourseRepository courseRepository;
    @Mock private ReviewRepository reviewRepository;
    @Mock private EnrollmentRepository enrollmentRepository;

    @InjectMocks
    private SearchService searchService;

    @Test
    void buildQuery_alwaysEnforcesPublishedStatusEvenWithKeyword() {
        SearchRequest req = new SearchRequest();
        req.setQuery("spring boot");
        req.setFreeOnly(true);
        req.setMinRating(4.0);

        Query query = searchService.buildQuery(req);
        assertThat(query.isBool()).isTrue();
        assertThat(query.bool().must()).hasSize(1);
        assertThat(query.bool().filter())
                .anySatisfy(f -> assertThat(f.isTerm() && "status".equals(f.term().field())
                        && "PUBLISHED".equals(f.term().value().stringValue())).isTrue());
    }

    @Test
    void search_validatesBoundsAndWrapsIoErrorsAsBadGateway() throws Exception {
        SearchRequest badPage = new SearchRequest();
        badPage.setPage(-1);
        assertThatThrownBy(() -> searchService.search(badPage))
                .isInstanceOf(BusinessValidationException.class);

        SearchRequest badSize = new SearchRequest();
        badSize.setSize(0);
        assertThatThrownBy(() -> searchService.search(badSize))
                .isInstanceOf(BusinessValidationException.class);

        SearchRequest badPrice = new SearchRequest();
        badPrice.setMinPrice(BigDecimal.valueOf(500));
        badPrice.setMaxPrice(BigDecimal.valueOf(100));
        assertThatThrownBy(() -> searchService.search(badPrice))
                .isInstanceOf(BusinessValidationException.class);

        SearchRequest valid = new SearchRequest();
        valid.setQuery("java");
        when(elasticsearchClient.search(any(Function.class), eq(CourseDocument.class)))
                .thenThrow(new IOException("Connection refused"));

        assertThatThrownBy(() -> searchService.search(valid))
                .isInstanceOf(ExternalServiceException.class);
    }

    @Test
    void indexCourse_preservesRatingsAndClampsStudentCount() {
        User inst = User.builder().firstName("Akash").lastName("Bajeri").build();
        Course course = Course.builder()
                .id(12L).title("Java 21").description("Modern Java").status(CourseStatus.PUBLISHED)
                .price(BigDecimal.valueOf(499)).instructor(inst).build();

        when(reviewRepository.findAverageRatingByCourseId(12L)).thenReturn(4.44);
        when(enrollmentRepository.countByCourseIdAndStatusNot(12L, EnrollmentStatus.DROPPED)).thenReturn(9L);

        searchService.indexCourse(course);

        ArgumentCaptor<CourseDocument> captor = ArgumentCaptor.forClass(CourseDocument.class);
        verify(searchRepository).save(captor.capture());
        assertThat(captor.getValue().getAverageRating()).isEqualTo(4.4);
        assertThat(captor.getValue().getTotalStudents()).isEqualTo(9);
        assertThat(captor.getValue().getInstructorName()).isEqualTo("Akash Bajeri");

        CourseDocument doc = CourseDocument.builder().id("12").courseId(12L).totalStudents(0).build();
        when(searchRepository.findByCourseId(12L)).thenReturn(Optional.of(doc));
        searchService.updateStudentCount(12L, -1);
        assertThat(doc.getTotalStudents()).isZero();
    }

    @Test
    void reindexAllPublishedCourses_rebuildsFromPostgresData() {
        User inst = User.builder().firstName("Akash").lastName("B").build();
        Course c = Course.builder().id(1L).title("Spring").status(CourseStatus.PUBLISHED)
                .price(BigDecimal.ZERO).instructor(inst).build();

        when(courseRepository.findByStatus(CourseStatus.PUBLISHED)).thenReturn(List.of(c));
        when(reviewRepository.findAverageRatingsGroupedByCourse())
                .thenReturn(List.<Object[]>of(new Object[]{1L, 4.86}));
        when(enrollmentRepository.countByCourseIdAndStatusNot(1L, EnrollmentStatus.DROPPED)).thenReturn(15L);

        int count = searchService.reindexAllPublishedCourses();
        assertThat(count).isEqualTo(1);
        verify(searchRepository).deleteAll();
        verify(searchRepository).saveAll(argThat(docs -> {
            var it = docs.iterator();
            if (!it.hasNext()) return false;
            CourseDocument d = it.next();
            return d.getAverageRating() == 4.9 && d.getTotalStudents() == 15;
        }));
    }

    @Test
    void courseDocument_decodesRealElasticsearchHitWithClassAndDateOnlyPublishedAt() {
        String rawSourceJson = """
                {
                  "_class": "com.lms.search.document.CourseDocument",
                  "id": "2",
                  "courseId": 2,
                  "title": "HLS Video Streaming",
                  "description": "Streaming course",
                  "status": "PUBLISHED",
                  "instructorName": "System Admin",
                  "price": 0.0,
                  "averageRating": 5.0,
                  "totalStudents": 1,
                  "publishedAt": "2026-12-13"
                }
                """;

        JacksonJsonpMapper mapper = new JacksonJsonpMapper();
        var parser = mapper.jsonProvider().createParser(new StringReader(rawSourceJson));
        CourseDocument doc = mapper.deserialize(parser, CourseDocument.class);

        assertThat(doc.getCourseId()).isEqualTo(2L);
        assertThat(doc.getTitle()).isEqualTo("HLS Video Streaming");
        assertThat(doc.getAverageRating()).isEqualTo(5.0);
        assertThat(doc.getPublishedAt()).isEqualTo(java.time.LocalDateTime.of(2026, 12, 13, 0, 0));
    }
}
