package com.nikita.ratelimiter.model;

/**
 * Outcome of a single rate-limit check.
 *
 * @param allowed           true if the request is permitted
 * @param remaining         tokens / requests remaining after this call
 * @param limit             configured maximum (capacity / window limit)
 * @param retryAfterSeconds seconds until the next token is available (0 when allowed)
 */
public record RateLimitResult(
        boolean allowed,
        long remaining,
        long limit,
        long retryAfterSeconds
) {
    public static RateLimitResult allow(long remaining, long limit) {
        return new RateLimitResult(true, remaining, limit, 0L);
    }

    public static RateLimitResult deny(long limit, long retryAfterSeconds) {
        return new RateLimitResult(false, 0L, limit, retryAfterSeconds);
    }
}
