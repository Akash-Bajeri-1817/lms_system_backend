package com.lms.media.service;

import com.lms.exception.UnauthorizedException;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.util.Date;
import java.util.Objects;

/**
 * Generates and validates short-lived, user- and lesson-bound HLS streaming tokens.
 */
@Slf4j
@Service
public class StreamingTokenService {

    private static final String TOKEN_TYPE = "streaming";
    private static final long TOKEN_EXPIRY_MINUTES = 10L;
    private static final long TOKEN_EXPIRY_MS = TOKEN_EXPIRY_MINUTES * 60 * 1000;

    @Value("${application.security.jwt.secret-key}")
    private String secretKey;

    public long getTokenExpiryMinutes() {
        return TOKEN_EXPIRY_MINUTES;
    }

    public String generateStreamingToken(Long userId, Long lessonId) {
        return Jwts.builder()
                .subject(String.valueOf(userId))
                .claim("lessonId", lessonId)
                .claim("type", TOKEN_TYPE)
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + TOKEN_EXPIRY_MS))
                .signWith(getSigningKey())
                .compact();
    }

    public Claims validateStreamingToken(String token) {
        if (token == null || token.isBlank()) {
            throw new UnauthorizedException("Streaming token is required");
        }
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(getSigningKey())
                    .build()
                    .parseSignedClaims(token.trim())
                    .getPayload();

            if (!Objects.equals(TOKEN_TYPE, claims.get("type", String.class))) {
                throw new UnauthorizedException("Invalid streaming token type");
            }
            return claims;
        } catch (UnauthorizedException ex) {
            throw ex;
        } catch (JwtException | IllegalArgumentException ex) {
            log.warn("Invalid streaming token: {}", ex.getMessage());
            throw new UnauthorizedException("Invalid or expired streaming token");
        }
    }

    public Long validateAndExtractUserId(String token, Long expectedLessonId) {
        Claims claims = validateStreamingToken(token);
        try {
            Long tokenUserId = Long.parseLong(claims.getSubject());
            Number lessonClaim = claims.get("lessonId", Number.class);
            if (lessonClaim == null || !Objects.equals(lessonClaim.longValue(), expectedLessonId)) {
                throw new UnauthorizedException("Streaming token is not valid for this lesson");
            }
            return tokenUserId;
        } catch (UnauthorizedException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new UnauthorizedException("Invalid or expired streaming token");
        }
    }

    public boolean isValidFor(String token, Long userId, Long lessonId) {
        try {
            Long tokenUserId = validateAndExtractUserId(token, lessonId);
            return Objects.equals(tokenUserId, userId);
        } catch (UnauthorizedException ex) {
            return false;
        }
    }

    private SecretKey getSigningKey() {
        byte[] keyBytes = Decoders.BASE64.decode(secretKey);
        return Keys.hmacShaKeyFor(keyBytes);
    }
}
