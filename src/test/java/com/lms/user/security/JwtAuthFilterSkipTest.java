package com.lms.user.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.web.servlet.HandlerExceptionResolver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class JwtAuthFilterSkipTest {

    private final JwtAuthFilter filter = new JwtAuthFilter(
            mock(JwtService.class), mock(UserDetailsService.class), mock(HandlerExceptionResolver.class));

    @Test
    void authEndpoints_areNotFiltered_soExpiredTokensCanStillRefresh() {
        assertThat(filter.shouldNotFilter(new MockHttpServletRequest("POST", "/api/auth/refresh"))).isTrue();
    }

    @Test
    void otherEndpoints_areFiltered() {
        assertThat(filter.shouldNotFilter(new MockHttpServletRequest("GET", "/api/courses"))).isFalse();
    }
}