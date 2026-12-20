package com.lms.media.service;

import com.lms.exception.ExternalServiceException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Transcodes raw uploaded lesson videos into multi-bitrate watermarked HLS variants using FFmpeg.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TranscodingService {

    private static final List<VariantSpec> VARIANTS = List.of(
            new VariantSpec("720p", 1280, 720, 2000, 2_000_000),
            new VariantSpec("480p", 854, 480, 1000, 1_000_000),
            new VariantSpec("360p", 640, 360, 600, 600_000)
    );

    private static final List<String> CANDIDATE_FONT_PATHS = List.of(
            "C:/Windows/Fonts/arial.ttf",
            "C:/Windows/Fonts/segoeui.ttf",
            "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
            "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf",
            "/System/Library/Fonts/Supplemental/Arial.ttf"
    );

    private final S3Client s3Client;

    @Value("${aws.s3.bucket-name}")
    private String bucketName;

    @Value("${media.transcoding.timeout-minutes:15}")
    private long transcodingTimeoutMinutes = 15L;

    public List<String> transcodeVideo(Long lessonId, String rawVideoKey) {
        Path tempDir = null;
        List<String> transcodedKeys = new ArrayList<>();

        try {
            tempDir = Files.createTempDirectory("lms-transcode-");
            log.info("Transcoding video for lesson: {} in {}", lessonId, tempDir);

            Path rawVideoPath = tempDir.resolve("raw_video.mp4");
            downloadFromS3(rawVideoKey, rawVideoPath);
            log.info("Raw video downloaded: {} bytes", Files.size(rawVideoPath));

            String watermarkText = "LMS-L" + lessonId;
            List<VariantSpec> succeededVariants = new ArrayList<>();

            for (VariantSpec variant : VARIANTS) {
                log.info("Transcoding lesson {} to {}...", lessonId, variant.name());
                Path outputDir = tempDir.resolve(variant.name());
                Files.createDirectories(outputDir);
                Path m3u8Path = outputDir.resolve("index.m3u8");

                boolean success = runFFmpeg(rawVideoPath, m3u8Path, variant, watermarkText);
                if (success && Files.exists(m3u8Path)) {
                    String m3u8Key = uploadHlsSegments(lessonId, variant.name(), outputDir);
                    if (m3u8Key != null) {
                        transcodedKeys.add(m3u8Key);
                        succeededVariants.add(variant);
                        log.info("Transcoded and uploaded variant {} for lesson {}", variant.name(), lessonId);
                    }
                } else {
                    log.error("FFmpeg failed for variant {} on lesson {}", variant.name(), lessonId);
                }
            }

            if (succeededVariants.isEmpty()) {
                throw new IllegalStateException("FFmpeg failed for all target HLS resolutions");
            }

            String masterKey = generateMasterPlaylist(lessonId, succeededVariants, tempDir);
            transcodedKeys.add(0, masterKey);
            log.info("Transcoding complete for lesson: {}. Master playlist: {}", lessonId, masterKey);
            return transcodedKeys;
        } catch (Exception e) {
            log.error("Transcoding failed for lesson {}: {}", lessonId, e.getMessage());
            if (e instanceof ExternalServiceException externalEx) {
                throw externalEx;
            }
            throw new ExternalServiceException("Transcoding failed: " + e.getMessage(), e);
        } finally {
            if (tempDir != null) {
                cleanupTempDir(tempDir);
            }
        }
    }

    protected boolean runFFmpeg(Path inputPath, Path outputM3u8, VariantSpec variant, String watermarkText)
            throws IOException, InterruptedException {
        List<String> command = buildFFmpegCommand(inputPath, outputM3u8, variant, watermarkText, findSystemFontPath());
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(true);
        Process process = pb.start();

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                log.debug("FFmpeg: {}", line);
            }
        }

        boolean finished = process.waitFor(transcodingTimeoutMinutes, TimeUnit.MINUTES);
        if (!finished) {
            process.destroyForcibly();
            throw new ExternalServiceException(
                    "FFmpeg transcoding timed out after " + transcodingTimeoutMinutes + " minutes");
        }

        int exitCode = process.exitValue();
        if (exitCode == 0) {
            log.info("FFmpeg succeeded for {}x{}", variant.width(), variant.height());
        } else {
            log.error("FFmpeg failed with exit code {} for {}x{}", exitCode, variant.width(), variant.height());
        }
        return exitCode == 0;
    }

    List<String> buildFFmpegCommand(
            Path inputPath, Path outputM3u8, VariantSpec variant, String watermarkText, Optional<String> fontPath) {
        StringBuilder vf = new StringBuilder()
                .append("scale=w=").append(variant.width())
                .append(":h=").append(variant.height())
                .append(":force_original_aspect_ratio=decrease,")
                .append("pad=").append(variant.width()).append(":").append(variant.height())
                .append(":(ow-iw)/2:(oh-ih)/2,setsar=1");

        fontPath.ifPresent(font -> vf.append(",drawtext=fontfile='")
                .append(escapeFfmpegFilterValue(font))
                .append("':text='")
                .append(escapeFfmpegFilterValue(watermarkText))
                .append("':fontsize=14:fontcolor=white@0.08:x=10:y=10"));

        return List.of(
                "ffmpeg",
                "-i", inputPath.toString(),
                "-vf", vf.toString(),
                "-c:v", "libx264",
                "-pix_fmt", "yuv420p",
                "-b:v", variant.bitrateKbps() + "k",
                "-c:a", "aac",
                "-b:a", "128k",
                "-hls_time", "10",
                "-hls_list_size", "0",
                "-hls_segment_filename", outputM3u8.getParent().resolve("segment_%03d.ts").toString(),
                outputM3u8.toString(),
                "-y"
        );
    }

    protected Optional<String> findSystemFontPath() {
        return CANDIDATE_FONT_PATHS.stream()
                .filter(path -> Files.isReadable(Path.of(path)))
                .findFirst();
    }

    private String escapeFfmpegFilterValue(String value) {
        return value.replace("\\", "/").replace(":", "\\:").replace("'", "\\'");
    }

    private void downloadFromS3(String key, Path destination) {
        s3Client.getObject(
                GetObjectRequest.builder()
                        .bucket(bucketName)
                        .key(key)
                        .build(),
                destination
        );
    }

    private String uploadHlsSegments(Long lessonId, String resolution, Path outputDir) {
        String m3u8Key = null;
        File[] files = outputDir.toFile().listFiles();
        if (files == null) {
            return null;
        }
        for (File file : files) {
            String key = "videos/hls/lesson-" + lessonId + "/" + resolution + "/" + file.getName();
            s3Client.putObject(
                    PutObjectRequest.builder()
                            .bucket(bucketName)
                            .key(key)
                            .contentType(getContentType(file.getName()))
                            .build(),
                    RequestBody.fromFile(file)
            );
            if ("index.m3u8".equals(file.getName())) {
                m3u8Key = key;
            }
        }
        return m3u8Key;
    }

    String buildMasterPlaylistContent(List<VariantSpec> variants) {
        StringBuilder master = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n\n");
        for (VariantSpec variant : variants) {
            master.append("#EXT-X-STREAM-INF:BANDWIDTH=")
                    .append(variant.bandwidthBps())
                    .append(",RESOLUTION=")
                    .append(variant.width()).append("x").append(variant.height())
                    .append(",NAME=\"").append(variant.name()).append("\"\n")
                    .append(variant.name()).append("/index.m3u8\n\n");
        }
        return master.toString();
    }

    private String generateMasterPlaylist(Long lessonId, List<VariantSpec> variants, Path tempDir) throws IOException {
        Path masterPath = tempDir.resolve("master.m3u8");
        Files.writeString(masterPath, buildMasterPlaylistContent(variants));

        String masterKey = "videos/hls/lesson-" + lessonId + "/master.m3u8";
        s3Client.putObject(
                PutObjectRequest.builder()
                        .bucket(bucketName)
                        .key(masterKey)
                        .contentType("application/vnd.apple.mpegurl")
                        .build(),
                RequestBody.fromFile(masterPath.toFile())
        );
        return masterKey;
    }

    private String getContentType(String filename) {
        if (filename.endsWith(".m3u8")) {
            return "application/vnd.apple.mpegurl";
        }
        if (filename.endsWith(".ts")) {
            return "video/MP2T";
        }
        return "application/octet-stream";
    }

    private void cleanupTempDir(Path tempDir) {
        try (var paths = Files.walk(tempDir)) {
            paths.sorted(Comparator.reverseOrder())
                    .map(Path::toFile)
                    .forEach(File::delete);
            log.info("Cleaned up temp directory: {}", tempDir);
        } catch (IOException e) {
            log.warn("Failed to cleanup temp directory: {}", e.getMessage());
        }
    }

    public record VariantSpec(String name, int width, int height, int bitrateKbps, int bandwidthBps) {
    }
}
