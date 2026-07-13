package com.nikita.ratelimiter.algorithm;

import java.time.Clock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Single-instance token-bucket with lazy refill.
 *
 * This class is intentionally framework-free so it can be unit-tested with a
 * fake {@link Clock} — no Redis, no Spring context required.
 *
 * Invariants:
 *   - Tokens never exceed {@code capacity}.
 *   - Refill is computed lazily: elapsed time since last refill determines how
 *     many tokens to add before attempting a consume.
 *   - Partial elapsed periods accumulate (residual milliseconds are preserved).
 *
 * Thread-safety: a ReentrantLock guards all mutable state so this class is safe
 * to share across threads for the in-memory profile. In production the Redis Lua
 * implementation replaces this per-bucket; see {@link RedisTokenBucketLimiter}.
 */
public class TokenBucket {

    private final long capacity;
    private final double refillTokensPerMs;
    private final Clock clock;

    private double tokens;
    private long lastRefillMs;

    private final ReentrantLock lock = new ReentrantLock();

    /**
     * @param capacity      maximum tokens (= burst size)
     * @param refillTokens  tokens added per {@code refillPeriodMs} milliseconds
     * @param refillPeriodMs period over which {@code refillTokens} accumulate
     * @param clock         clock used to compute elapsed time (inject for tests)
     */
    public TokenBucket(long capacity, long refillTokens, long refillPeriodMs, Clock clock) {
        if (capacity <= 0) throw new IllegalArgumentException("capacity must be > 0");
        if (refillTokens <= 0) throw new IllegalArgumentException("refillTokens must be > 0");
        if (refillPeriodMs <= 0) throw new IllegalArgumentException("refillPeriodMs must be > 0");

        this.capacity = capacity;
        this.refillTokensPerMs = (double) refillTokens / refillPeriodMs;
        this.clock = clock;
        this.tokens = capacity;   // start full
        this.lastRefillMs = clock.millis();
    }

    /**
     * Attempt to consume {@code requested} tokens.
     *
     * @return true if tokens were available and consumed; false otherwise
     */
    public boolean tryConsume(int requested) {
        lock.lock();
        try {
            refill();
            if (tokens >= requested) {
                tokens -= requested;
                return true;
            }
            return false;
        } finally {
            lock.unlock();
        }
    }

    /** Current token count (snapshot, for metrics/testing). */
    public double getTokens() {
        lock.lock();
        try {
            refill();
            return tokens;
        } finally {
            lock.unlock();
        }
    }

    private void refill() {
        long now = clock.millis();
        long elapsed = now - lastRefillMs;
        if (elapsed <= 0) return;

        double tokensToAdd = elapsed * refillTokensPerMs;
        tokens = Math.min(capacity, tokens + tokensToAdd);
        lastRefillMs = now;
    }
}
