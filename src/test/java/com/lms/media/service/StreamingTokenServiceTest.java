package com.lms.media.service;

import com.lms.exception.UnauthorizedException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StreamingTokenServiceTest {

    private static final String TEST_SECRET =
            "dGVzdEp3dFNlY3JldEtleUZvclVuaXRBbmRJbnRlZ3JhdGlvbjMyQnl0ZXM=";

    private StreamingTokenService streamingTokenService;

    @BeforeEach
    void setUp() {
        streamingTokenService = new StreamingTokenService();
        ReflectionTestUtils.setField(streamingTokenService, "secretKey", TEST_SECRET);
    }

    @Test
    void generateAndValidateToken_succeedsForMatchingUserAndLesson() {
        String token = streamingTokenService.generateStreamingToken(42L, 99L);

        assertThat(streamingTokenService.isValidFor(token, 42L, 99L)).isTrue();
        assertThat(streamingTokenService.validateAndExtractUserId(token, 99L)).isEqualTo(42L);
    }

    @Test
    void supportsUnpaddedBase64SecretFromEnv() {
        String envStyleKey = "3f8a9b2c1d4e5f6a7b8c9d0e1f2a3b4c5d6e7f8a9b0c1d2e3f4a5b6c7d8e9f0";
        ReflectionTestUtils.setField(streamingTokenService, "secretKey", envStyleKey);

        String token = streamingTokenService.generateStreamingToken(7L, 12L);
        assertThat(streamingTokenService.isValidFor(token, 7L, 12L)).isTrue();
    }

    @Test
    void isValidFor_returnsFalseForWrongUserOrLesson() {
        String token = streamingTokenService.generateStreamingToken(42L, 99L);

        assertThat(streamingTokenService.isValidFor(token, 43L, 99L)).isFalse();
        assertThat(streamingTokenService.isValidFor(token, 42L, 100L)).isFalse();
    }

    @Test
    void validateStreamingToken_rejectsAccessJwtWithoutStreamingType() {
        String nonStreamingJwt = Jwts.builder()
                .subject("42")
                .claim("lessonId", 99L)
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(Keys.hmacShaKeyFor(Decoders.BASE64.decode(TEST_SECRET)))
                .compact();

        assertThatThrownBy(() -> streamingTokenService.validateStreamingToken(nonStreamingJwt))
                .isInstanceOf(UnauthorizedException.class);
        assertThat(streamingTokenService.isValidFor(nonStreamingJwt, 42L, 99L)).isFalse();
    }

    @Test
    void validateStreamingToken_rejectsBlankOrTamperedToken() {
        assertThatThrownBy(() -> streamingTokenService.validateStreamingToken(" "))
                .isInstanceOf(UnauthorizedException.class);
        assertThatThrownBy(() -> streamingTokenService.validateStreamingToken("tampered.jwt.token"))
                .isInstanceOf(UnauthorizedException.class);
    }

    @Test
    void validateStreamingToken_rejectsTokensSignedWithRawJwtSecretWhenUsingDerivedKey() {
        String rawJwtSignedStreamingToken = Jwts.builder()
                .subject("42")
                .claim("lessonId", 99L)
                .claim("type", "streaming")
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(Keys.hmacShaKeyFor(Decoders.BASE64.decode(TEST_SECRET)))
                .compact();

        assertThatThrownBy(() -> streamingTokenService.validateStreamingToken(rawJwtSignedStreamingToken))
                .isInstanceOf(UnauthorizedException.class);
    }
}
