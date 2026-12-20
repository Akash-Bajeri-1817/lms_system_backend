package com.lms.user.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lms.common.ApiResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Applies a fixed-window rate limit per client IP and (for credential endpoints) per normalized target email.
 * Spoofable X-Forwarded-For headers are ignored unless explicitly enabled for a trusted reverse proxy.
 */
@Component
@RequiredArgsConstructor
public class AuthRateLimitFilter extends OncePerRequestFilter {

    private static final Set<String> RATE_LIMITED_PATHS = Set.of(
            "/api/auth/login",
            "/api/auth/register",
            "/api/auth/forgot-password",
            "/api/auth/reset-password"
    );
    private static final Set<String> ACCOUNT_SCOPED_PATHS = Set.of(
            "/api/auth/login",
            "/api/auth/forgot-password"
    );
    private static final int MAX_TRACKED_KEYS = 10_000;
    private static final int MAX_INSPECTED_BODY_BYTES = 16 * 1024;

    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<String, WindowCounter> counters = new ConcurrentHashMap<>();

    @Value("${application.security.rate-limit.enabled:true}")
    private boolean enabled = true;

    @Value("${application.security.rate-limit.max-requests:20}")
    private int maxRequests = 20;

    @Value("${application.security.rate-limit.account-max-requests:10}")
    private int accountMaxRequests = 10;

    @Value("${application.security.rate-limit.window-seconds:60}")
    private long windowSeconds = 60L;

    @Value("${application.security.rate-limit.trust-forwarded-headers:false}")
    private boolean trustForwardedHeaders = false;

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        if (!enabled) {
            return true;
        }
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !RATE_LIMITED_PATHS.contains(path);
    }

    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain
    ) throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        long nowMillis = System.currentTimeMillis();
        long windowMillis = Math.max(1L, windowSeconds) * 1000L;

        if (counters.size() > MAX_TRACKED_KEYS) {
            counters.entrySet().removeIf(entry -> nowMillis - entry.getValue().windowStartMillis >= windowMillis);
        }

        String ipKey = "ip:" + resolveClientIp(request) + ":" + path;
        long ipRetryAfter = recordAndCheckLimit(ipKey, maxRequests, nowMillis, windowMillis);
        if (ipRetryAfter > 0) {
            writeTooManyRequests(response, ipRetryAfter);
            return;
        }

        HttpServletRequest downstreamRequest = request;
        if (ACCOUNT_SCOPED_PATHS.contains(path) && isJsonRequest(request) && request.getContentLengthLong() <= MAX_INSPECTED_BODY_BYTES) {
            byte[] cachedBytes = request.getInputStream().readNBytes(MAX_INSPECTED_BODY_BYTES);
            downstreamRequest = new CachedBodyHttpServletRequest(request, cachedBytes);

            String email = extractEmail(cachedBytes);
            if (email != null) {
                String accountKey = "acct:" + email + ":" + path;
                long acctRetryAfter = recordAndCheckLimit(accountKey, accountMaxRequests, nowMillis, windowMillis);
                if (acctRetryAfter > 0) {
                    writeTooManyRequests(response, acctRetryAfter);
                    return;
                }
            }
        }

        filterChain.doFilter(downstreamRequest, response);
    }

    private long recordAndCheckLimit(String key, int limit, long nowMillis, long windowMillis) {
        WindowCounter counter = counters.compute(key, (k, existing) -> {
            if (existing == null || nowMillis - existing.windowStartMillis >= windowMillis) {
                return new WindowCounter(nowMillis, new AtomicInteger(1));
            }
            existing.count.incrementAndGet();
            return existing;
        });

        if (counter.count.get() > limit) {
            return Math.max(1L, (windowMillis - (nowMillis - counter.windowStartMillis)) / 1000L);
        }
        return 0L;
    }

    private void writeTooManyRequests(HttpServletResponse response, long retryAfterSeconds) throws IOException {
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader("Retry-After", String.valueOf(retryAfterSeconds));
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getWriter(),
                ApiResponse.error("Too many requests — please try again later"));
    }

    private String resolveClientIp(HttpServletRequest request) {
        if (trustForwardedHeaders) {
            String forwardedFor = request.getHeader("X-Forwarded-For");
            if (forwardedFor != null && !forwardedFor.isBlank()) {
                return forwardedFor.split(",")[0].trim();
            }
        }
        return request.getRemoteAddr() != null ? request.getRemoteAddr() : "unknown";
    }

    private boolean isJsonRequest(HttpServletRequest request) {
        String contentType = request.getContentType();
        return contentType != null && contentType.toLowerCase(Locale.ROOT).contains(MediaType.APPLICATION_JSON_VALUE);
    }

    private String extractEmail(byte[] bodyBytes) {
        if (bodyBytes.length == 0) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(bodyBytes);
            JsonNode emailNode = root.get("email");
            if (emailNode != null && emailNode.isTextual()) {
                String trimmed = emailNode.asText().trim().toLowerCase(Locale.ROOT);
                return trimmed.isEmpty() ? null : trimmed;
            }
        } catch (IOException ignored) {
            // Malformed JSON is left to Spring MVC validation downstream
        }
        return null;
    }

    private record WindowCounter(long windowStartMillis, AtomicInteger count) {
    }

    private static final class CachedBodyHttpServletRequest extends HttpServletRequestWrapper {
        private final byte[] cachedBody;

        private CachedBodyHttpServletRequest(HttpServletRequest request, byte[] cachedBody) {
            super(request);
            this.cachedBody = cachedBody;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream bais = new ByteArrayInputStream(cachedBody);
            return new ServletInputStream() {
                @Override
                public boolean isFinished() {
                    return bais.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException("Async read listener not supported");
                }

                @Override
                public int read() {
                    return bais.read();
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }
}
