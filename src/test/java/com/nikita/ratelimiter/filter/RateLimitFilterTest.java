package com.nikita.ratelimiter.filter;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Integration tests for the rate-limit filter running against the full
 * Spring Boot application context.
 *
 * The "test" profile activates:
 *   - application-test.yml  (limits: default=5, fast-key=2)
 *   - @Profile("test") InMemoryRateLimiter bean (no Redis required)
 *   - Redis auto-configuration is excluded via application-test.yml
 *
 * Test scenarios verified:
 *   1. First N requests within limit → HTTP 200, decreasing X-RateLimit-Remaining
 *   2. (N+1)th request → HTTP 429 with Retry-After and X-RateLimit-* headers
 *   3. /actuator/** is excluded from rate limiting
 *   4. Missing API key falls back to the "anonymous" default bucket
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RateLimitFilterTest {

    @Autowired
    private MockMvc mockMvc;

    // ---------------------------------------------------------------------------
    // default policy: limit=5, fast-key policy: limit=2
    // ---------------------------------------------------------------------------

    @Test
    void firstRequestAllowedWithRateLimitHeaders() throws Exception {
        mockMvc.perform(get("/api/v1/ping").header("X-API-Key", "header-check-key"))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-RateLimit-Limit"))
                .andExpect(header().exists("X-RateLimit-Remaining"))
                .andExpect(header().exists("X-RateLimit-Reset"));
    }

    @Test
    void requestsWithinLimitAllReturnOk() throws Exception {
        String key = "within-limit-key-" + System.nanoTime(); // unique key per test

        // Default policy = 5 requests; fire exactly 5
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(get("/api/v1/ping").header("X-API-Key", key))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void remainingDecreasesWithEachRequest() throws Exception {
        String key = "decreasing-remaining-" + System.nanoTime();

        long prev = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            MvcResult result = mockMvc.perform(get("/api/v1/ping").header("X-API-Key", key))
                    .andExpect(status().isOk())
                    .andReturn();

            long remaining = Long.parseLong(result.getResponse().getHeader("X-RateLimit-Remaining"));
            assertThat(remaining).isLessThan(prev);
            prev = remaining;
        }
    }

    @Test
    void sixthRequestExceedsDefaultLimitAndReturns429() throws Exception {
        String key = "exceed-default-" + System.nanoTime();

        // Exhaust the 5-request default limit
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(get("/api/v1/ping").header("X-API-Key", key))
                    .andExpect(status().isOk());
        }

        // The 6th must be blocked
        mockMvc.perform(get("/api/v1/ping").header("X-API-Key", key))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(header().string("X-RateLimit-Remaining", "0"));
    }

    @Test
    void thirdRequestExceedsFastKeyLimit() throws Exception {
        // fast-key has limit=2 in application-test.yml
        String key = "fast-key";

        mockMvc.perform(get("/api/v1/ping").header("X-API-Key", key))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/ping").header("X-API-Key", key))
                .andExpect(status().isOk());

        // 3rd request must be blocked
        mockMvc.perform(get("/api/v1/ping").header("X-API-Key", key))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));
    }

    @Test
    void retryAfterHeaderIsPresentAndPositiveOn429() throws Exception {
        String key = "retry-after-check-" + System.nanoTime();

        for (int i = 0; i < 5; i++) {
            mockMvc.perform(get("/api/v1/ping").header("X-API-Key", key))
                    .andExpect(status().isOk());
        }

        MvcResult result = mockMvc.perform(get("/api/v1/ping").header("X-API-Key", key))
                .andExpect(status().isTooManyRequests())
                .andReturn();

        String retryAfter = result.getResponse().getHeader("Retry-After");
        assertThat(retryAfter).isNotNull();
        assertThat(Long.parseLong(retryAfter)).isGreaterThan(0L);
    }

    @Test
    void actuatorEndpointIsNotRateLimited() throws Exception {
        // Hit /actuator/health many times — should never get 429
        for (int i = 0; i < 20; i++) {
            mockMvc.perform(get("/actuator/health"))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void missingApiKeyFallsBackToDefaultPolicy() throws Exception {
        // No X-API-Key header — uses "anonymous" bucket with default limit=5
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(get("/api/v1/quote"))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void responseBodyIs429JsonOnBlock() throws Exception {
        String key = "body-check-" + System.nanoTime();

        for (int i = 0; i < 5; i++) {
            mockMvc.perform(get("/api/v1/ping").header("X-API-Key", key))
                    .andExpect(status().isOk());
        }

        mockMvc.perform(get("/api/v1/ping").header("X-API-Key", key))
                .andExpect(status().isTooManyRequests())
                .andExpect(content().contentType("application/json"))
                .andExpect(jsonPath("$.error").value("Too Many Requests"));
    }
}
