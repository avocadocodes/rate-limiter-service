package com.nikita.ratelimiter.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Micrometer counters for rate-limiter decisions.
 *
 * Metrics emitted:
 *   ratelimiter_requests_total{key="...", outcome="allowed"}
 *   ratelimiter_requests_total{key="...", outcome="blocked"}
 *
 * These are scraped by Prometheus at /actuator/prometheus.
 */
@Component
public class RateLimiterMetrics {

    private static final String METRIC_NAME = "ratelimiter_requests_total";
    private static final String TAG_KEY     = "key";
    private static final String TAG_OUTCOME = "outcome";

    private final MeterRegistry registry;

    public RateLimiterMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void recordAllowed(String apiKey) {
        counter(apiKey, "allowed").increment();
    }

    public void recordBlocked(String apiKey) {
        counter(apiKey, "blocked").increment();
    }

    private Counter counter(String apiKey, String outcome) {
        return Counter.builder(METRIC_NAME)
                .description("Total rate-limit decisions")
                .tag(TAG_KEY, sanitize(apiKey))
                .tag(TAG_OUTCOME, outcome)
                .register(registry);
    }

    private String sanitize(String key) {
        if (key == null || key.isBlank()) return "anonymous";
        // Truncate overly long keys to keep label cardinality sane
        return key.length() > 64 ? key.substring(0, 64) : key;
    }
}
