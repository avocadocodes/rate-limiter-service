package com.nikita.ratelimiter.algorithm;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pure unit tests for {@link TokenBucket}.
 *
 * No Spring context, no Redis, no network. A fake clock is injected so time is
 * deterministic and tests run in microseconds.
 */
class TokenBucketTest {

    // Capacity = 5, refill 5 tokens per 1000ms (5 tokens/s)
    private static final long CAPACITY       = 5L;
    private static final long REFILL_TOKENS  = 5L;
    private static final long REFILL_PERIOD  = 1_000L; // 1 second

    /** Mutable fake clock backed by an AtomicLong of epoch-millis. */
    private static Clock fakeClock(AtomicLong millis) {
        return new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return Instant.ofEpochMilli(millis.get()); }
            @Override public long millis() { return millis.get(); }
        };
    }

    @Test
    void allowsBurstUpToCapacity() {
        AtomicLong now = new AtomicLong(0L);
        TokenBucket bucket = new TokenBucket(CAPACITY, REFILL_TOKENS, REFILL_PERIOD, fakeClock(now));

        // Consume all tokens rapidly (no time advance)
        for (int i = 0; i < CAPACITY; i++) {
            assertThat(bucket.tryConsume(1))
                    .as("request %d should be allowed", i + 1)
                    .isTrue();
        }
    }

    @Test
    void deniesWhenBucketIsEmpty() {
        AtomicLong now = new AtomicLong(0L);
        TokenBucket bucket = new TokenBucket(CAPACITY, REFILL_TOKENS, REFILL_PERIOD, fakeClock(now));

        // Drain the bucket
        for (int i = 0; i < CAPACITY; i++) {
            bucket.tryConsume(1);
        }

        assertThat(bucket.tryConsume(1))
                .as("next request beyond capacity must be denied")
                .isFalse();
    }

    @Test
    void refillsAfterOneFullPeriod() {
        AtomicLong now = new AtomicLong(0L);
        TokenBucket bucket = new TokenBucket(CAPACITY, REFILL_TOKENS, REFILL_PERIOD, fakeClock(now));

        // Drain completely
        for (int i = 0; i < CAPACITY; i++) {
            bucket.tryConsume(1);
        }
        assertThat(bucket.tryConsume(1)).isFalse();

        // Advance exactly one refill period
        now.addAndGet(REFILL_PERIOD);

        // Should be full again
        for (int i = 0; i < CAPACITY; i++) {
            assertThat(bucket.tryConsume(1))
                    .as("after full refill, request %d should be allowed", i + 1)
                    .isTrue();
        }
    }

    @Test
    void partialRefillAllowsPartialConsumption() {
        AtomicLong now = new AtomicLong(0L);
        TokenBucket bucket = new TokenBucket(CAPACITY, REFILL_TOKENS, REFILL_PERIOD, fakeClock(now));

        // Drain all 5 tokens
        for (int i = 0; i < CAPACITY; i++) {
            bucket.tryConsume(1);
        }

        // Advance half the refill period → should add 2.5 tokens → floor = 2 usable
        now.addAndGet(REFILL_PERIOD / 2);

        assertThat(bucket.tryConsume(1)).isTrue();
        assertThat(bucket.tryConsume(1)).isTrue();
    }

    @Test
    void neverExceedsCapacity() {
        AtomicLong now = new AtomicLong(0L);
        TokenBucket bucket = new TokenBucket(CAPACITY, REFILL_TOKENS, REFILL_PERIOD, fakeClock(now));

        // Advance 10× the refill period without consuming anything
        now.addAndGet(REFILL_PERIOD * 10);

        // Tokens must be capped at CAPACITY, not 50
        assertThat(bucket.getTokens())
                .as("tokens must not exceed capacity even after many periods idle")
                .isLessThanOrEqualTo(CAPACITY);
    }

    @Test
    void multiTokenConsumeIsAtomic() {
        AtomicLong now = new AtomicLong(0L);
        TokenBucket bucket = new TokenBucket(CAPACITY, REFILL_TOKENS, REFILL_PERIOD, fakeClock(now));

        // Bucket has 5 tokens; consume 5 in one call
        assertThat(bucket.tryConsume(5)).isTrue();
        assertThat(bucket.tryConsume(1)).isFalse();
    }

    @Test
    void denyWhenRequestedExceedsAvailable() {
        AtomicLong now = new AtomicLong(0L);
        TokenBucket bucket = new TokenBucket(CAPACITY, REFILL_TOKENS, REFILL_PERIOD, fakeClock(now));

        // Consume 4 of 5
        for (int i = 0; i < 4; i++) {
            bucket.tryConsume(1);
        }

        // Try to consume 2 — only 1 remains
        assertThat(bucket.tryConsume(2))
                .as("consuming more tokens than available must be denied")
                .isFalse();
    }
}
