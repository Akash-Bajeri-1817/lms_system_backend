package com.lms.media.consumer;

import com.lms.course.entity.Lesson;
import com.lms.course.entity.MediaStatus;
import com.lms.course.repository.LessonRepository;
import com.lms.media.event.VideoUploadedEvent;
import com.lms.media.producer.VideoEventProducer;
import com.lms.media.service.TranscodingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/**
 * Consumes uploaded video events, triggers HLS transcoding with an idempotency guard, and updates lesson media status.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VideoTranscodingConsumer {

    private final TranscodingService transcodingService;
    private final LessonRepository lessonRepository;
    private final VideoEventProducer videoEventProducer;

    @KafkaListener(
            topics = VideoEventProducer.TOPIC,
            groupId = "${spring.kafka.consumer.group-id:lms-transcoding-group}",
            concurrency = "${spring.kafka.listener.concurrency:1}"
    )
    public void handleVideoUploaded(VideoUploadedEvent event) {
        log.info("Received {} event for lesson: {}", VideoEventProducer.TOPIC, event.getLessonId());

        Optional<Lesson> lessonOpt = lessonRepository.findById(event.getLessonId());
        if (lessonOpt.isEmpty()) {
            log.warn("Skipping transcoding event — lesson {} no longer exists", event.getLessonId());
            return;
        }

        Lesson existing = lessonOpt.get();
        if (existing.getMediaStatus() == MediaStatus.READY
                && existing.getContentUrl() != null
                && existing.getContentUrl().endsWith(".m3u8")) {
            log.info("Skipping duplicate transcoding event — lesson {} is already READY ({})",
                    event.getLessonId(), existing.getContentUrl());
            return;
        }

        try {
            List<String> transcodedKeys = transcodingService.transcodeVideo(
                    event.getLessonId(),
                    event.getRawVideoKey()
            );
            String masterPlaylistKey = transcodedKeys.get(0);

            lessonRepository.findById(event.getLessonId())
                    .ifPresent(lesson -> {
                        lesson.setContentUrl(masterPlaylistKey);
                        lesson.setMediaStatus(MediaStatus.READY);
                        lessonRepository.save(lesson);
                        log.info("Lesson {} updated with HLS playlist: {}", event.getLessonId(), masterPlaylistKey);
                    });
        } catch (Exception e) {
            log.error("Transcoding failed for lesson {}: {}", event.getLessonId(), e.getMessage());
            lessonRepository.findById(event.getLessonId())
                    .ifPresent(lesson -> {
                        lesson.setMediaStatus(MediaStatus.FAILED);
                        lessonRepository.save(lesson);
                    });
            try {
                videoEventProducer.publishTranscodingFailed(event, e.getMessage());
            } catch (Exception dltEx) {
                log.error("Failed to publish DLT event for lesson {}: {}", event.getLessonId(), dltEx.getMessage());
            }
        }
    }
}
