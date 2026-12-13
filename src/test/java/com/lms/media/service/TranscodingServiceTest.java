package com.lms.media.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TranscodingServiceTest {

    @Mock
    private S3Client s3Client;

    private TranscodingService transcodingService;

    @BeforeEach
    void setUp() {
        transcodingService = spy(new TranscodingService(s3Client));
        ReflectionTestUtils.setField(transcodingService, "bucketName", "lms-media-bucket");
    }

    @Test
    void buildFFmpegCommand_includesEvenPaddingAndFontfileWhenAvailable() {
        var variant = new TranscodingService.VariantSpec("720p", 1280, 720, 2000, 2_000_000);
        Path input = Path.of("raw_video.mp4");
        Path output = Path.of("720p/index.m3u8");

        List<String> withFont = transcodingService.buildFFmpegCommand(
                input, output, variant, "LMS-L5", Optional.of("C:/Windows/Fonts/arial.ttf"));
        String filterWithFont = withFont.get(withFont.indexOf("-vf") + 1);
        assertThat(filterWithFont)
                .contains("force_original_aspect_ratio=decrease")
                .contains("pad=1280:720")
                .contains("drawtext=fontfile='C\\:/Windows/Fonts/arial.ttf'");

        List<String> withoutFont = transcodingService.buildFFmpegCommand(
                input, output, variant, "LMS-L5", Optional.empty());
        String filterWithoutFont = withoutFont.get(withoutFont.indexOf("-vf") + 1);
        assertThat(filterWithoutFont).doesNotContain("drawtext");
    }

    @Test
    void buildMasterPlaylistContent_usesRelativeVariantPaths() {
        String content = transcodingService.buildMasterPlaylistContent(List.of(
                new TranscodingService.VariantSpec("720p", 1280, 720, 2000, 2_000_000),
                new TranscodingService.VariantSpec("360p", 640, 360, 600, 600_000)
        ));

        assertThat(content)
                .contains("#EXTM3U")
                .contains("\n720p/index.m3u8\n")
                .contains("\n360p/index.m3u8\n")
                .doesNotContain("videos/hls/");
    }

    @Test
    void transcodeVideo_uploadsSegmentsAndMasterPlaylistFirst() throws Exception {
        when(s3Client.getObject(any(GetObjectRequest.class), any(Path.class)))
                .thenAnswer(inv -> {
                    Path dest = inv.getArgument(1);
                    Files.writeString(dest, "raw-bytes");
                    return GetObjectResponse.builder().build();
                });

        doAnswer(inv -> {
            Path outputM3u8 = inv.getArgument(1);
            Files.writeString(outputM3u8, "#EXTM3U\nsegment_000.ts\n");
            Files.writeString(outputM3u8.getParent().resolve("segment_000.ts"), "ts-bytes");
            return true;
        }).when(transcodingService).runFFmpeg(any(), any(), any(), anyString());

        List<String> keys = transcodingService.transcodeVideo(15L, "videos/raw/lesson-15/raw.mp4");

        assertThat(keys).hasSize(4);
        assertThat(keys.get(0)).isEqualTo("videos/hls/lesson-15/master.m3u8");
        assertThat(keys).contains(
                "videos/hls/lesson-15/720p/index.m3u8",
                "videos/hls/lesson-15/480p/index.m3u8",
                "videos/hls/lesson-15/360p/index.m3u8"
        );
        verify(s3Client, atLeast(7)).putObject(any(PutObjectRequest.class), any(RequestBody.class));
    }

    @Test
    void transcodeVideo_throwsWhenAllVariantsFail() throws Exception {
        when(s3Client.getObject(any(GetObjectRequest.class), any(Path.class)))
                .thenAnswer(inv -> {
                    Files.writeString(inv.getArgument(1), "raw-bytes");
                    return GetObjectResponse.builder().build();
                });
        doReturn(false).when(transcodingService).runFFmpeg(any(), any(), any(), anyString());

        assertThatThrownBy(() -> transcodingService.transcodeVideo(15L, "videos/raw/lesson-15/raw.mp4"))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("FFmpeg failed");
        verify(s3Client, never()).putObject(any(PutObjectRequest.class), any(RequestBody.class));
    }
}
