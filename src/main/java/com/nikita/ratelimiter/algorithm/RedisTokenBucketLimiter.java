package com.nikita.ratelimiter.algorithm;

import com.nikita.ratelimiter.model.RateLimitResult;
import com.nikita.ratelimiter.model.RateLimiter;
import com.nikita.ratelimiter.policy.PolicyResolver;
import com.nikita.ratelimiter.policy.RatePolicy;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.List;

/**
 * Distributed token-bucket rate limiter using Redis + Lua.
 *
 * WHY LUA FOR ATOMICITY
 * ---------------------
 * A naïve approach reads the current bucket state (GET), computes the updated
 * value in application code, then writes it back (SET). Under concurrent load
 * from multiple application instances this is a read-modify-write race:
 *
 *   Instance A: reads tokens=5, computes 4, hasn't written yet
 *   Instance B: reads tokens=5, computes 4, writes tokens=4
 *   Instance A: writes tokens=4  ← B's decrement is lost; two requests consumed one token
 *
 * Redis executes Lua scripts atomically — the entire script runs as a single
 * command from Redis's perspective, with no other client able to interleave
 * between the reads and writes inside the script. This is equivalent to a
 * database transaction for this single key, without the overhead of WATCH/MULTI/EXEC.
 *
 * ALGORITHM
 * ---------
 * State per key (Redis hash):
 *   tokens       – current token count (float stored as string)
 *   last_refill  – epoch milliseconds of last refill
 *
 * On each call:
 *   1. Read current state (or initialise to full bucket).
 *   2. Compute tokens earned since last_refill = elapsed_ms * (capacity / window_ms).
 *   3. Cap at capacity (never exceed burst).
 *   4. If tokens >= requested, subtract and allow; else deny.
 *   5. Write back new state with a TTL = 2 × window_seconds (auto-cleanup for idle keys).
 *   6. Return [allowed, remaining, retry_after_seconds].
 */
public class RedisTokenBucketLimiter implements RateLimiter {

    // language=Lua
    private static final String LUA_SCRIPT = """
            local key           = KEYS[1]
            local capacity      = tonumber(ARGV[1])
            local refill_ms     = tonumber(ARGV[2])
            local requested     = tonumber(ARGV[3])
            local now_ms        = tonumber(ARGV[4])
            local ttl_seconds   = tonumber(ARGV[5])

            local tokens_key      = key .. ":tokens"
            local last_refill_key = key .. ":last_refill"

            local tokens      = tonumber(redis.call("GET", tokens_key))
            local last_refill = tonumber(redis.call("GET", last_refill_key))

            if tokens == nil then
                tokens      = capacity
                last_refill = now_ms
            end

            -- Lazy refill: add tokens proportional to elapsed time
            local elapsed   = now_ms - last_refill
            local to_add    = (elapsed / refill_ms) * capacity
            tokens = math.min(capacity, tokens + to_add)
            last_refill = now_ms

            local allowed       = 0
            local remaining     = 0
            local retry_after   = 0

            if tokens >= requested then
                tokens    = tokens - requested
                allowed   = 1
                remaining = math.floor(tokens)
            else
                remaining   = 0
                -- seconds until one more token is available
                local deficit       = requested - tokens
                local ms_per_token  = refill_ms / capacity
                retry_after = math.ceil((deficit * ms_per_token) / 1000)
            end

            redis.call("SET", tokens_key,      tokens,      "PX", ttl_seconds * 1000)
            redis.call("SET", last_refill_key, last_refill, "PX", ttl_seconds * 1000)

            return {allowed, remaining, math.floor(capacity), retry_after}
            """;

    private final RedisTemplate<String, String> redisTemplate;
    private final DefaultRedisScript<List<Long>> script;
    private final PolicyResolver policyResolver;

    @SuppressWarnings("unchecked")
    public RedisTokenBucketLimiter(RedisTemplate<String, String> redisTemplate,
                                   PolicyResolver policyResolver) {
        this.redisTemplate = redisTemplate;
        this.policyResolver = policyResolver;

        this.script = new DefaultRedisScript<>();
        this.script.setScriptText(LUA_SCRIPT);
        this.script.setResultType((Class<List<Long>>) (Class<?>) List.class);
    }

    @Override
    public RateLimitResult tryConsume(String key, int tokens) {
        RatePolicy policy = policyResolver.resolve(key);
        long capacity    = policy.burst();
        long windowMs    = policy.windowSeconds() * 1000L;
        long nowMs       = System.currentTimeMillis();
        long ttlSeconds  = policy.windowSeconds() * 2;

        List<Long> result = redisTemplate.execute(
                script,
                List.of("rl:tb:" + key),
                String.valueOf(capacity),
                String.valueOf(windowMs),
                String.valueOf(tokens),
                String.valueOf(nowMs),
                String.valueOf(ttlSeconds)
        );

        if (result == null || result.size() < 4) {
            // Redis unavailable — fail open to avoid blocking all traffic
            return RateLimitResult.allow(capacity, capacity);
        }

        boolean allowed       = result.get(0) == 1L;
        long    remaining     = result.get(1);
        long    limit         = result.get(2);
        long    retryAfter    = result.get(3);

        return new RateLimitResult(allowed, remaining, limit, retryAfter);
    }
}
