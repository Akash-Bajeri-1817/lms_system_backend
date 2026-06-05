package com.lms.media.service;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.util.Base64;
import java.util.Date;

@Slf4j
@Service
public class StreamingTokenService {

    @Value("${application.security.jwt.secret-key}")
    private String secretKey;

    // token valid for only 10 minutes
    private static final long TOKEN_EXPIRY_MS = 10 * 60 * 1000;

    // generate a streaming token tied to user + lesson
    public String generateStreamingToken(Long userId, Long lessonId) {
        return Jwts.builder()
                .subject(String.valueOf(userId))
                .claim("lessonId", lessonId)
                .claim("type", "streaming")
                .issuedAt(new Date())
                .expiration(new Date(
                        System.currentTimeMillis() + TOKEN_EXPIRY_MS
                ))
                .signWith(getSigningKey())
                .compact();
    }

    // validate token and extract claims
    public Claims validateStreamingToken(String token) {
        return Jwts.parser()
                .verifyWith(getSigningKey())
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    // verify token belongs to correct user and lesson
    public boolean isValidFor(String token, Long userId,
                              Long lessonId) {
        try {
            Claims claims = validateStreamingToken(token);
            Long tokenUserId = Long.parseLong(claims.getSubject());
            Long tokenLessonId = claims.get("lessonId", Long.class);

            return tokenUserId.equals(userId)
                    && tokenLessonId.equals(lessonId);
        } catch (Exception e) {
            log.warn("Invalid streaming token: {}", e.getMessage());
            return false;
        }
    }

    private SecretKey getSigningKey() {
        byte[] keyBytes = Base64.getDecoder().decode(secretKey);
        return Keys.hmacShaKeyFor(keyBytes);
    }
}