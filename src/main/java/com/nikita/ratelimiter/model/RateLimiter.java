package com.nikita.ratelimiter.model;

/**
 * Core rate-limiter contract.
 *
 * Implementations must be thread-safe. For distributed deployments the check
 * and decrement must be atomic (see Redis+Lua implementations).
 */
public interface RateLimiter {

    /**
     * Attempt to consume {@code tokens} from the bucket / window for {@code key}.
     *
     * @param key    uniquely identifies the rate-limit bucket (e.g. the API key)
     * @param tokens number of tokens to consume (typically 1 per request)
     * @return result indicating whether the request is allowed and the current quota state
     */
    RateLimitResult tryConsume(String key, int tokens);
}
