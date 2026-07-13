package com.nikita.ratelimiter.policy;

/**
 * Immutable rate-limit policy for a single API key.
 *
 * @param limit         maximum requests (or token-bucket capacity)
 * @param windowSeconds rolling window size / token-bucket refill period in seconds
 * @param burst         token-bucket max burst; equals limit for sliding-window
 */
public record RatePolicy(long limit, long windowSeconds, long burst) {

    /** Convenience: tokens refilled per second (fractional, used in Lua). */
    public double refillRatePerSecond() {
        return (double) limit / windowSeconds;
    }
}
