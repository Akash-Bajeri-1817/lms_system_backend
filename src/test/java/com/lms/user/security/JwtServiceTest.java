package com.lms.user.security;

import com.lms.user.entity.Role;
import com.lms.user.entity.User;
import io.jsonwebtoken.ExpiredJwtException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtServiceTest {

    private JwtService jwtService;
    private User user;

    @BeforeEach
    void setUp() {
        jwtService = new JwtService();
        ReflectionTestUtils.setField(
                jwtService,
                "secretKey",
                "dGVzdEp3dFNlY3JldEtleUZvclVuaXRBbmRJbnRlZ3JhdGlvbjMyQnl0ZXM="
        );
        ReflectionTestUtils.setField(jwtService, "accessTokenExpiration", 900_000L);
        ReflectionTestUtils.setField(jwtService, "refreshTokenExpiration", 604_800_000L);

        user = User.builder()
                .id(42L)
                .email("student@lms.com")
                .firstName("Test")
                .lastName("Student")
                .password("encoded")
                .role(Role.STUDENT)
                .enabled(true)
                .build();
    }

    @Test
    void generateToken_embedsUsernameAndValidatesAgainstUser() {
        String token = jwtService.generateToken(user);

        assertThat(jwtService.extractUsername(token)).isEqualTo("student@lms.com");
        assertThat(jwtService.isTokenValid(token, user)).isTrue();
        assertThat(jwtService.getAccessTokenExpirationSeconds()).isEqualTo(900L);
        assertThat(jwtService.getRefreshTokenExpirationMs()).isEqualTo(604_800_000L);
    }

    @Test
    void extractUsername_expiredToken_throwsExpiredJwtException() {
        ReflectionTestUtils.setField(jwtService, "accessTokenExpiration", -10_000L);
        String expired = jwtService.generateToken(user);

        assertThatThrownBy(() -> jwtService.extractUsername(expired))
                .isInstanceOf(ExpiredJwtException.class);
    }
}
