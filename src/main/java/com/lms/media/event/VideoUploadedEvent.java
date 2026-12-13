package com.lms.media.event;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class VideoUploadedEvent {
    private Long lessonId;
    private String rawVideoKey;
    private String originalFileName;
    private String failureReason;
}
