package com.lms.media.consumer;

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

/**
 * Consumes uploaded video events, triggers HLS transcoding, and updates lesson media status.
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
            groupId = "${spring.kafka.consumer.group-id:lms-transcoding-group}"
    )
    public void handleVideoUploaded(VideoUploadedEvent event) {
        log.info("Received {} event for lesson: {}", VideoEventProducer.TOPIC, event.getLessonId());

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
