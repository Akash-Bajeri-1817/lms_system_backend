package com.lms.media.service;

import com.lms.exception.BusinessValidationException;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

/**
 * Verifies uploaded file magic bytes against declared MIME types so spoofed headers are rejected before storage or FFmpeg.
 */
final class FileSignatureValidator {

    private static final int HEADER_BYTES = 16;

    private FileSignatureValidator() {
    }

    static void validateMagicBytes(MultipartFile file, String normalizedMimeType) throws IOException {
        byte[] header = new byte[HEADER_BYTES];
        int read;
        try (InputStream is = file.getInputStream()) {
            read = is.readNBytes(header, 0, HEADER_BYTES);
        }

        if (!matchesSignature(normalizedMimeType.toLowerCase(Locale.ROOT), header, read)) {
            throw new BusinessValidationException(
                    "Uploaded file content does not match declared type: " + normalizedMimeType
            );
        }
    }

    private static boolean matchesSignature(String mime, byte[] b, int len) {
        return switch (mime) {
            case "image/jpeg" -> len >= 3 && u(b[0]) == 0xFF && u(b[1]) == 0xD8 && u(b[2]) == 0xFF;
            case "image/png" -> len >= 8
                    && u(b[0]) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G'
                    && b[4] == 0x0D && b[5] == 0x0A && b[6] == 0x1A && b[7] == 0x0A;
            case "image/webp" -> len >= 12
                    && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                    && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P';
            case "video/mp4", "video/quicktime" -> len >= 8
                    && b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p';
            case "video/mpeg" -> len >= 4
                    && b[0] == 0x00 && b[1] == 0x00 && b[2] == 0x01
                    && (u(b[3]) == 0xBA || u(b[3]) == 0xB3);
            case "application/pdf" -> len >= 5
                    && b[0] == '%' && b[1] == 'P' && b[2] == 'D' && b[3] == 'F' && b[4] == '-';
            case "application/vnd.ms-powerpoint" -> len >= 8
                    && u(b[0]) == 0xD0 && u(b[1]) == 0xCF && u(b[2]) == 0x11 && u(b[3]) == 0xE0
                    && u(b[4]) == 0xA1 && u(b[5]) == 0xB1 && u(b[6]) == 0x1A && u(b[7]) == 0xE1;
            case "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> len >= 4
                    && b[0] == 'P' && b[1] == 'K'
                    && ((u(b[2]) == 0x03 && u(b[3]) == 0x04) || (u(b[2]) == 0x05 && u(b[3]) == 0x06));
            default -> false;
        };
    }

    private static int u(byte value) {
        return value & 0xFF;
    }
}
