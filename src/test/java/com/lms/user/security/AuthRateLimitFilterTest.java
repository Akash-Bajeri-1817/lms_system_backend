package com.lms.user.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AuthRateLimitFilterTest {

    private AuthRateLimitFilter filter;

    @BeforeEach
    void setUp() {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        filter = new AuthRateLimitFilter(mapper);
        ReflectionTestUtils.setField(filter, "enabled", true);
        ReflectionTestUtils.setField(filter, "maxRequests", 2);
        ReflectionTestUtils.setField(filter, "windowSeconds", 60L);
    }

    @Test
    void authEndpoint_blocksBurstWith429AndAllowsNonAuthRoutes() throws Exception {
        FilterChain chain = mock(FilterChain.class);

        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/auth/login");
            req.setRemoteAddr("10.0.0.5");
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, chain);
            assertThat(res.getStatus()).isEqualTo(200);
        }
        verify(chain, times(2)).doFilter(any(), any());

        MockHttpServletRequest blockedReq = new MockHttpServletRequest("POST", "/api/auth/login");
        blockedReq.setRemoteAddr("10.0.0.5");
        MockHttpServletResponse blockedRes = new MockHttpServletResponse();
        filter.doFilter(blockedReq, blockedRes, chain);

        assertThat(blockedRes.getStatus()).isEqualTo(429);
        assertThat(blockedRes.getHeader("Retry-After")).isNotBlank();
        assertThat(blockedRes.getContentAsString()).contains("Too many requests");
        verify(chain, times(2)).doFilter(any(), any());

        MockHttpServletRequest publicReq = new MockHttpServletRequest("GET", "/api/courses/published");
        publicReq.setRemoteAddr("10.0.0.5");
        MockHttpServletResponse publicRes = new MockHttpServletResponse();
        filter.doFilter(publicReq, publicRes, chain);
        assertThat(publicRes.getStatus()).isEqualTo(200);
        verify(chain, times(3)).doFilter(any(), any());
    }

    @Test
    void spoofedXForwardedFor_isIgnoredWhenUntrustedAndAccountThrottleAppliesAcrossIps() throws Exception {
        ReflectionTestUtils.setField(filter, "maxRequests", 5);
        ReflectionTestUtils.setField(filter, "accountMaxRequests", 2);
        ReflectionTestUtils.setField(filter, "trustForwardedHeaders", false);

        FilterChain chain = mock(FilterChain.class);
        byte[] loginBody = "{\"email\":\"Victim@LMS.local\",\"password\":\"bad\"}".getBytes();

        // Spoofed X-Forwarded-For from same remoteAddr should still share IP key AND trigger per-account limit at 3rd try
        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/auth/login");
            req.setRemoteAddr("10.0.0." + (i + 1));
            req.addHeader("X-Forwarded-For", "198.51.100." + i);
            req.setContentType("application/json");
            req.setContent(loginBody);
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, chain);
            assertThat(res.getStatus()).isEqualTo(200);
        }

        // Verify body is preserved for downstream controllers
        verify(chain, times(2)).doFilter(argThat(req -> {
            try {
                return new String(req.getInputStream().readAllBytes()).contains("Victim@LMS.local");
            } catch (Exception e) {
                return false;
            }
        }), any());

        // 3rd attempt from a completely different IP targeting same email -> 429 per-account throttle
        MockHttpServletRequest thirdIpReq = new MockHttpServletRequest("POST", "/api/auth/login");
        thirdIpReq.setRemoteAddr("10.0.0.99");
        thirdIpReq.setContentType("application/json");
        thirdIpReq.setContent(loginBody);
        MockHttpServletResponse thirdIpRes = new MockHttpServletResponse();
        filter.doFilter(thirdIpReq, thirdIpRes, chain);

        assertThat(thirdIpRes.getStatus()).isEqualTo(429);
        verify(chain, times(2)).doFilter(any(), any());
    }

    @Test
    void untrustedXForwardedFor_cannotBypassIpBucket() throws Exception {
        ReflectionTestUtils.setField(filter, "maxRequests", 2);
        ReflectionTestUtils.setField(filter, "trustForwardedHeaders", false);
        FilterChain chain = mock(FilterChain.class);

        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/auth/register");
            req.setRemoteAddr("203.0.113.10");
            req.addHeader("X-Forwarded-For", "1.2.3." + i);
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, chain);
            assertThat(res.getStatus()).isEqualTo(200);
        }

        MockHttpServletRequest spoofed = new MockHttpServletRequest("POST", "/api/auth/register");
        spoofed.setRemoteAddr("203.0.113.10");
        spoofed.addHeader("X-Forwarded-For", "9.9.9.9");
        MockHttpServletResponse blocked = new MockHttpServletResponse();
        filter.doFilter(spoofed, blocked, chain);

        assertThat(blocked.getStatus()).isEqualTo(429);
    }
}
