package com.nikita.ratelimiter.filter;

import com.nikita.ratelimiter.metrics.RateLimiterMetrics;
import com.nikita.ratelimiter.model.RateLimitResult;
import com.nikita.ratelimiter.model.RateLimiter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Servlet filter that enforces per-API-key rate limits on every request
 * before it reaches the controllers.
 *
 * API key is read from the {@code X-API-Key} header. Requests without a key
 * are treated as "anonymous" and subject to the default policy.
 *
 * On allow: sets X-RateLimit-* informational headers and continues the chain.
 * On deny:  returns HTTP 429 with Retry-After and X-RateLimit-* headers; the
 *           chain is NOT continued (response is committed here).
 *
 * Paths excluded from limiting:
 *   /actuator/**  – health/metrics endpoints must always be reachable
 *   /swagger-ui   – documentation
 *   /v3/api-docs  – OpenAPI spec
 *   /              – static content (demo page)
 */
@Component
@Order(1)
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

    static final String HEADER_API_KEY    = "X-API-Key";
    static final String HEADER_LIMIT      = "X-RateLimit-Limit";
    static final String HEADER_REMAINING  = "X-RateLimit-Remaining";
    static final String HEADER_RESET      = "X-RateLimit-Reset";
    static final String HEADER_RETRY      = "Retry-After";

    private final RateLimiter rateLimiter;
    private final RateLimiterMetrics metrics;

    public RateLimitFilter(RateLimiter rateLimiter, RateLimiterMetrics metrics) {
        this.rateLimiter = rateLimiter;
        this.metrics     = metrics;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.startsWith("/actuator")
                || path.startsWith("/swagger-ui")
                || path.startsWith("/v3/api-docs")
                || path.equals("/")
                || path.startsWith("/static");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String apiKey = resolveKey(request);
        RateLimitResult result = rateLimiter.tryConsume(apiKey, 1);

        setRateLimitHeaders(response, result);

        if (result.allowed()) {
            metrics.recordAllowed(apiKey);
            chain.doFilter(request, response);
        } else {
            metrics.recordBlocked(apiKey);
            log.debug("Rate limit exceeded for key={} remaining={}", apiKey, result.remaining());
            sendTooManyRequests(response, result);
        }
    }

    private String resolveKey(HttpServletRequest request) {
        String key = request.getHeader(HEADER_API_KEY);
        return (key != null && !key.isBlank()) ? key : "anonymous";
    }

    private void setRateLimitHeaders(HttpServletResponse response, RateLimitResult result) {
        response.setHeader(HEADER_LIMIT,     String.valueOf(result.limit()));
        response.setHeader(HEADER_REMAINING, String.valueOf(result.remaining()));
        long resetEpoch = System.currentTimeMillis() / 1000 + result.retryAfterSeconds();
        response.setHeader(HEADER_RESET, String.valueOf(resetEpoch));
    }

    private void sendTooManyRequests(HttpServletResponse response,
                                     RateLimitResult result) throws IOException {
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader(HEADER_RETRY, String.valueOf(result.retryAfterSeconds()));

        String body = """
                {"error":"Too Many Requests","retryAfterSeconds":%d,"limit":%d}"""
                .formatted(result.retryAfterSeconds(), result.limit());
        response.getWriter().write(body);
    }
}
