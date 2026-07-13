package com.nikita.ratelimiter.algorithm;

import com.nikita.ratelimiter.model.RateLimitResult;
import com.nikita.ratelimiter.model.RateLimiter;
import com.nikita.ratelimiter.policy.PolicyResolver;
import com.nikita.ratelimiter.policy.RatePolicy;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-process rate limiter backed by per-key {@link TokenBucket} instances.
 *
 * Used in the "test" Spring profile so the full filter+controller stack can be
 * exercised in MockMvc tests without a Redis connection. Not suitable for
 * multi-instance production use.
 */
public class InMemoryRateLimiter implements RateLimiter {

    private final PolicyResolver policyResolver;
    private final Clock clock;
    private final ConcurrentHashMap<String, TokenBucket> buckets = new ConcurrentHashMap<>();

    public InMemoryRateLimiter(PolicyResolver policyResolver, Clock clock) {
        this.policyResolver = policyResolver;
        this.clock = clock;
    }

    @Override
    public RateLimitResult tryConsume(String key, int tokens) {
        RatePolicy policy = policyResolver.resolve(key);

        TokenBucket bucket = buckets.computeIfAbsent(key, k ->
                new TokenBucket(
                        policy.burst(),
                        policy.limit(),
                        policy.windowSeconds() * 1000L,
                        clock
                )
        );

        boolean allowed = bucket.tryConsume(tokens);
        long remaining  = (long) bucket.getTokens();

        if (allowed) {
            return RateLimitResult.allow(remaining, policy.burst());
        } else {
            long retryAfter = (long) Math.ceil(1.0 / policy.refillRatePerSecond());
            return RateLimitResult.deny(policy.burst(), retryAfter);
        }
    }
}
