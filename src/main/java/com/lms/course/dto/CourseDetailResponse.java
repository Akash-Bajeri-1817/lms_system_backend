package com.lms.course.dto;

import com.lms.course.entity.CourseStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CourseDetailResponse {
    private Long id;
    private String title;
    private String description;
    private String slug;
    private CourseStatus status;
    private BigDecimal price;
    private String thumbnailUrl;
    private Long instructorId;
    private String instructorName;
    private int totalModules;
    private int totalLessons;
    private List<ModuleResponse> modules;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
