package com.lms.media.consumer;

import com.lms.course.entity.Lesson;
import com.lms.course.entity.MediaStatus;
import com.lms.course.repository.LessonRepository;
import com.lms.media.event.VideoUploadedEvent;
import com.lms.media.producer.VideoEventProducer;
import com.lms.media.service.TranscodingService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class VideoTranscodingConsumerTest {

    @Mock private TranscodingService transcodingService;
    @Mock private LessonRepository lessonRepository;
    @Mock private VideoEventProducer videoEventProducer;

    @InjectMocks
    private VideoTranscodingConsumer consumer;

    @Test
    void handleVideoUploaded_updatesLessonUrlAndMarksReady() {
        Lesson lesson = Lesson.builder().id(8L).mediaStatus(MediaStatus.PROCESSING).build();
        VideoUploadedEvent event = VideoUploadedEvent.builder()
                .lessonId(8L)
                .rawVideoKey("videos/raw/lesson-8/raw.mp4")
                .originalFileName("intro.mp4")
                .build();

        when(transcodingService.transcodeVideo(8L, "videos/raw/lesson-8/raw.mp4"))
                .thenReturn(List.of("videos/hls/lesson-8/master.m3u8"));
        when(lessonRepository.findById(8L)).thenReturn(Optional.of(lesson));

        consumer.handleVideoUploaded(event);

        assertThat(lesson.getContentUrl()).isEqualTo("videos/hls/lesson-8/master.m3u8");
        assertThat(lesson.getMediaStatus()).isEqualTo(MediaStatus.READY);
        verify(lessonRepository).save(lesson);
        verify(videoEventProducer, never()).publishTranscodingFailed(any(), anyString());
    }

    @Test
    void handleVideoUploaded_onFailureMarksFailedAndPublishesDlt() {
        Lesson lesson = Lesson.builder().id(8L).mediaStatus(MediaStatus.PROCESSING).build();
        VideoUploadedEvent event = VideoUploadedEvent.builder()
                .lessonId(8L)
                .rawVideoKey("videos/raw/lesson-8/raw.mp4")
                .originalFileName("intro.mp4")
                .build();

        when(transcodingService.transcodeVideo(8L, "videos/raw/lesson-8/raw.mp4"))
                .thenThrow(new RuntimeException("FFmpeg crashed"));
        when(lessonRepository.findById(8L)).thenReturn(Optional.of(lesson));

        consumer.handleVideoUploaded(event);

        assertThat(lesson.getMediaStatus()).isEqualTo(MediaStatus.FAILED);
        verify(lessonRepository).save(lesson);
        verify(videoEventProducer).publishTranscodingFailed(event, "FFmpeg crashed");
    }

    @Test
    void handleVideoUploaded_skipsAlreadyReadyLesson() {
        Lesson readyLesson = Lesson.builder()
                .id(8L)
                .mediaStatus(MediaStatus.READY)
                .contentUrl("videos/hls/lesson-8/master.m3u8")
                .build();
        VideoUploadedEvent event = VideoUploadedEvent.builder()
                .lessonId(8L)
                .rawVideoKey("videos/raw/lesson-8/raw.mp4")
                .originalFileName("intro.mp4")
                .build();

        when(lessonRepository.findById(8L)).thenReturn(Optional.of(readyLesson));

        consumer.handleVideoUploaded(event);

        verifyNoInteractions(transcodingService);
        verify(lessonRepository, never()).save(any());
    }
}
