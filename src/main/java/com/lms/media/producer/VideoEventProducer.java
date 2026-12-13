package com.lms.media.producer;

import com.lms.media.event.VideoUploadedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Publishes video upload and dead-letter events to Kafka for asynchronous HLS transcoding.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class VideoEventProducer {

    public static final String TOPIC = "video.uploaded";
    public static final String DLT_TOPIC = "video.uploaded.DLT";

    private final KafkaTemplate<String, VideoUploadedEvent> kafkaTemplate;

    public void publishVideoUploaded(Long lessonId, String rawVideoKey, String originalFileName) {
        VideoUploadedEvent event = VideoUploadedEvent.builder()
                .lessonId(lessonId)
                .rawVideoKey(rawVideoKey)
                .originalFileName(originalFileName)
                .build();

        kafkaTemplate.send(TOPIC, String.valueOf(lessonId), event);
        log.info("Published {} event for lesson: {}", TOPIC, lessonId);
    }

    public void publishTranscodingFailed(VideoUploadedEvent failedEvent, String reason) {
        VideoUploadedEvent dltEvent = VideoUploadedEvent.builder()
                .lessonId(failedEvent.getLessonId())
                .rawVideoKey(failedEvent.getRawVideoKey())
                .originalFileName(failedEvent.getOriginalFileName())
                .failureReason(reason)
                .build();

        kafkaTemplate.send(DLT_TOPIC, String.valueOf(failedEvent.getLessonId()), dltEvent);
        log.warn("Published failed transcoding event to {} for lesson: {}", DLT_TOPIC, failedEvent.getLessonId());
    }
}
