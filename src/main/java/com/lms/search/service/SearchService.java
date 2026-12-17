package com.lms.search.service;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.ElasticsearchException;
import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch._types.SortOptions;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import com.lms.common.PageResponse;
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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Indexes published courses in Elasticsearch and executes filtered full-text course searches.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SearchService {

    private static final int MAX_PAGE_SIZE = 50;

    private final CourseSearchRepository searchRepository;
    private final ElasticsearchClient elasticsearchClient;
    private final CourseRepository courseRepository;
    private final ReviewRepository reviewRepository;
    private final EnrollmentRepository enrollmentRepository;

    public void indexCourse(Course course) {
        Double dbAverage = reviewRepository.findAverageRatingByCourseId(course.getId());
        long activeEnrollments = enrollmentRepository.countByCourseIdAndStatusNot(
                course.getId(), EnrollmentStatus.DROPPED);

        CourseDocument existing = searchRepository.findByCourseId(course.getId()).orElse(null);
        double avgRating = dbAverage != null
                ? roundAverage(dbAverage)
                : (existing != null && existing.getAverageRating() != null ? existing.getAverageRating() : 0.0);
        int totalStudents = activeEnrollments > 0
                ? (int) activeEnrollments
                : (existing != null && existing.getTotalStudents() != null ? existing.getTotalStudents() : 0);

        CourseDocument document = toDocument(course, avgRating, totalStudents);
        searchRepository.save(document);
        log.info("Course indexed in Elasticsearch: {}", course.getTitle());
    }

    public void removeCourse(Long courseId) {
        searchRepository.deleteByCourseId(courseId);
        log.info("Course removed from Elasticsearch: {}", courseId);
    }

    public void updateStudentCount(Long courseId, int delta) {
        searchRepository.findByCourseId(courseId).ifPresent(doc -> {
            int current = doc.getTotalStudents() != null ? doc.getTotalStudents() : 0;
            doc.setTotalStudents(Math.max(0, current + delta));
            searchRepository.save(doc);
        });
    }

    public void updateCourseRating(Long courseId, Double averageRating) {
        searchRepository.findByCourseId(courseId).ifPresent(doc -> {
            doc.setAverageRating(roundAverage(averageRating));
            searchRepository.save(doc);
            log.info("Updated rating for course {}: {}", courseId, doc.getAverageRating());
        });
    }

    @Transactional(readOnly = true)
    public int reindexAllPublishedCourses() {
        List<Course> publishedCourses = courseRepository.findByStatus(CourseStatus.PUBLISHED);
        Map<Long, Double> avgByCourse = new HashMap<>();
        for (Object[] row : reviewRepository.findAverageRatingsGroupedByCourse()) {
            Long cId = ((Number) row[0]).longValue();
            Double avg = row[1] != null ? ((Number) row[1]).doubleValue() : 0.0;
            avgByCourse.put(cId, roundAverage(avg));
        }

        List<CourseDocument> docs = new ArrayList<>();
        for (Course course : publishedCourses) {
            int totalStudents = (int) enrollmentRepository.countByCourseIdAndStatusNot(
                    course.getId(), EnrollmentStatus.DROPPED);
            double avgRating = avgByCourse.getOrDefault(course.getId(), 0.0);
            docs.add(toDocument(course, avgRating, totalStudents));
        }

        try {
            searchRepository.deleteAll();
            if (!docs.isEmpty()) {
                searchRepository.saveAll(docs);
            }
            log.info("Reindexed {} published courses into Elasticsearch", docs.size());
            return docs.size();
        } catch (Exception ex) {
            log.error("Elasticsearch reindex failed: {}", ex.getMessage());
            throw new ExternalServiceException("Failed to rebuild course search index", ex);
        }
    }

    public PageResponse<com.lms.search.dto.SearchResponse> search(SearchRequest request) {
        validateSearchRequest(request);

        try {
            SearchResponse<CourseDocument> response = elasticsearchClient.search(s -> s
                            .index("courses")
                            .from(request.getPage() * request.getSize())
                            .size(request.getSize())
                            .query(buildQuery(request))
                            .sort(buildSort(request)),
                    CourseDocument.class
            );

            List<com.lms.search.dto.SearchResponse> results = new ArrayList<>();
            for (Hit<CourseDocument> hit : response.hits().hits()) {
                CourseDocument doc = hit.source();
                if (doc != null) {
                    results.add(com.lms.search.dto.SearchResponse.builder()
                            .courseId(hit.id())
                            .id(doc.getCourseId())
                            .title(doc.getTitle())
                            .description(doc.getDescription())
                            .instructorName(doc.getInstructorName())
                            .price(doc.getPrice())
                            .averageRating(doc.getAverageRating())
                            .totalStudents(doc.getTotalStudents())
                            .status(doc.getStatus())
                            .score(hit.score() != null ? hit.score().floatValue() : 0f)
                            .build());
                }
            }

            long totalHits = response.hits().total() != null ? response.hits().total().value() : 0;
            int totalPages = totalHits == 0 ? 0 : (int) Math.ceil((double) totalHits / request.getSize());

            return PageResponse.<com.lms.search.dto.SearchResponse>builder()
                    .content(results)
                    .currentPage(request.getPage())
                    .pageSize(request.getSize())
                    .totalElements(totalHits)
                    .totalPages(totalPages)
                    .hasNext((long) (request.getPage() + 1) * request.getSize() < totalHits)
                    .hasPrevious(request.getPage() > 0)
                    .build();
        } catch (IOException | ElasticsearchException e) {
            log.error("Elasticsearch search failed: {}", e.getMessage(), e);
            throw new ExternalServiceException("Course search is temporarily unavailable", e);
        }
    }

    Query buildQuery(SearchRequest request) {
        return Query.of(q -> q.bool(b -> {
            b.filter(f -> f.term(t -> t.field("status").value("PUBLISHED")));

            if (request.getQuery() != null && !request.getQuery().isBlank()) {
                String term = request.getQuery().trim();
                b.must(m -> m.multiMatch(mm -> mm
                        .query(term)
                        .fields("title^3", "instructorName^2", "description^1")
                        .fuzziness("AUTO")
                ));
            }

            if (Boolean.TRUE.equals(request.getFreeOnly())) {
                b.filter(f -> f.term(t -> t.field("price").value(0)));
            }

            if (request.getMinPrice() != null || request.getMaxPrice() != null) {
                b.filter(f -> f.range(r -> r.number(n -> {
                    n.field("price");
                    if (request.getMinPrice() != null) {
                        n.gte(request.getMinPrice().doubleValue());
                    }
                    if (request.getMaxPrice() != null) {
                        n.lte(request.getMaxPrice().doubleValue());
                    }
                    return n;
                })));
            }

            if (request.getMinRating() != null) {
                b.filter(f -> f.range(r -> r.number(n -> n
                        .field("averageRating")
                        .gte(request.getMinRating())
                )));
            }

            return b;
        }));
    }

    SortOptions buildSort(SearchRequest request) {
        String sortBy = request.getSortBy() == null ? "relevance" : request.getSortBy();
        return switch (sortBy) {
            case "price_asc" -> SortOptions.of(s -> s.field(f -> f.field("price").order(SortOrder.Asc)));
            case "price_desc" -> SortOptions.of(s -> s.field(f -> f.field("price").order(SortOrder.Desc)));
            case "rating" -> SortOptions.of(s -> s.field(f -> f.field("averageRating").order(SortOrder.Desc)));
            case "newest" -> SortOptions.of(s -> s.field(f -> f.field("publishedAt").order(SortOrder.Desc)));
            default -> SortOptions.of(s -> s.score(sc -> sc.order(SortOrder.Desc)));
        };
    }

    private void validateSearchRequest(SearchRequest request) {
        if (request.getPage() < 0) {
            throw new BusinessValidationException("Page index must be 0 or greater");
        }
        if (request.getSize() < 1 || request.getSize() > MAX_PAGE_SIZE) {
            throw new BusinessValidationException("Page size must be between 1 and " + MAX_PAGE_SIZE);
        }
        if (request.getMinPrice() != null && request.getMinPrice().compareTo(BigDecimal.ZERO) < 0) {
            throw new BusinessValidationException("Minimum price cannot be negative");
        }
        if (request.getMaxPrice() != null && request.getMaxPrice().compareTo(BigDecimal.ZERO) < 0) {
            throw new BusinessValidationException("Maximum price cannot be negative");
        }
        if (request.getMinPrice() != null && request.getMaxPrice() != null
                && request.getMinPrice().compareTo(request.getMaxPrice()) > 0) {
            throw new BusinessValidationException("minPrice cannot exceed maxPrice");
        }
        if (request.getMinRating() != null && (request.getMinRating() < 0.0 || request.getMinRating() > 5.0)) {
            throw new BusinessValidationException("minRating must be between 0 and 5");
        }
    }

    private CourseDocument toDocument(Course course, double avgRating, int totalStudents) {
        String instructorName = course.getInstructor() != null
                ? (course.getInstructor().getFirstName() + " " + course.getInstructor().getLastName()).trim()
                : "";
        return CourseDocument.builder()
                .id(String.valueOf(course.getId()))
                .courseId(course.getId())
                .title(course.getTitle())
                .description(course.getDescription())
                .status(course.getStatus().name())
                .instructorName(instructorName)
                .price(course.getPrice())
                .averageRating(avgRating)
                .totalStudents(totalStudents)
                .publishedAt(course.getUpdatedAt())
                .build();
    }

    private double roundAverage(Double value) {
        return value == null ? 0.0 : Math.round(value * 10.0) / 10.0;
    }
}
