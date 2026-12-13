package com.lms.course.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(of = "id")
@ToString(exclude = "module")
@Entity
@Table(name = "lessons")
public class Lesson {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "module_id", nullable = false)
    private Module module;

    @Column(nullable = false)
    private String title;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(name = "content_url", length = 500)
    private String contentUrl;

    @Column(name = "thumbnail_url", length = 500)
    private String thumbnailUrl;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private LessonType type;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "media_status", nullable = false, length = 20)
    private MediaStatus mediaStatus = MediaStatus.NONE;

    @Builder.Default
    @Column(nullable = false)
    private Integer duration = 0;

    @Builder.Default
    @Column(nullable = false)
    private Integer position = 0;

    @Builder.Default
    @Column(name = "is_free", nullable = false)
    private boolean free = false;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;
}
