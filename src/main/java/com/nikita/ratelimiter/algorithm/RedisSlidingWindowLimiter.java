package com.nikita.ratelimiter.algorithm;

import com.nikita.ratelimiter.model.RateLimitResult;
import com.nikita.ratelimiter.model.RateLimiter;
import com.nikita.ratelimiter.policy.PolicyResolver;
import com.nikita.ratelimiter.policy.RatePolicy;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.List;

/**
 * Distributed sliding-window-counter rate limiter using Redis + Lua.
 *
 * WHY LUA FOR ATOMICITY — same reasoning as {@link RedisTokenBucketLimiter}:
 * a GET → compute → SET sequence across two keys is a read-modify-write race
 * under concurrent load. Executing the entire check+update as a single Lua
 * script ensures no other client can observe or modify the counters between
 * our read and write.
 *
 * ALGORITHM
 * ---------
 * Two Redis counters per key:
 *   rl:sw:{key}:{current_window}  – requests in the current fixed window
 *   rl:sw:{key}:{previous_window} – requests in the previous fixed window (read-only here)
 *
 * Sliding estimate at time t inside the current window of duration W:
 *   elapsed_fraction = (now_ms % window_ms) / window_ms
 *   weighted_prev    = prev_count * (1 - elapsed_fraction)
 *   estimate         = current_count + weighted_prev
 *
 * If estimate + requested <= limit  →  allow, increment current counter.
 * Otherwise                         →  deny.
 *
 * This avoids the sharp reset boundary of a fixed-window counter (where a
 * burst at XX:59 and XX:00 allows 2× the limit) while being cheaper than a
 * sorted-set log of every request timestamp.
 *
 * TTL: each counter is set to expire at the end of the next full window so
 * Redis auto-cleans idle keys.
 */
public class RedisSlidingWindowLimiter implements RateLimiter {

    // language=Lua
    private static final String LUA_SCRIPT = """
            local limit          = tonumber(ARGV[1])
            local window_ms      = tonumber(ARGV[2])
            local requested      = tonumber(ARGV[3])
            local now_ms         = tonumber(ARGV[4])

            local current_window = math.floor(now_ms / window_ms)
            local prev_window    = current_window - 1

            local curr_key = KEYS[1] .. ":" .. current_window
            local prev_key = KEYS[1] .. ":" .. prev_window

            local curr_count = tonumber(redis.call("GET", curr_key)) or 0
            local prev_count = tonumber(redis.call("GET", prev_key)) or 0

            -- Weight of the previous window that still falls inside the sliding frame
            local elapsed_fraction = (now_ms % window_ms) / window_ms
            local weighted_prev    = prev_count * (1 - elapsed_fraction)
            local estimate         = curr_count + weighted_prev

            local allowed       = 0
            local remaining     = 0
            local retry_after   = 0

            if estimate + requested <= limit then
                redis.call("INCR",   curr_key)
                redis.call("PEXPIRE", curr_key, window_ms * 2)
                allowed   = 1
                remaining = math.max(0, math.floor(limit - estimate - requested))
            else
                allowed     = 0
                remaining   = 0
                -- wait until weighted_prev decays enough
                local excess        = estimate + requested - limit
                local ms_to_wait    = math.ceil((excess / prev_count) * window_ms)
                retry_after = math.ceil(ms_to_wait / 1000)
                if retry_after < 1 then retry_after = 1 end
            end

            return {allowed, remaining, limit, retry_after}
            """;

    private final RedisTemplate<String, String> redisTemplate;
    private final DefaultRedisScript<List<Long>> script;
    private final PolicyResolver policyResolver;

    @SuppressWarnings("unchecked")
    public RedisSlidingWindowLimiter(RedisTemplate<String, String> redisTemplate,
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
        long limit    = policy.limit();
        long windowMs = policy.windowSeconds() * 1000L;
        long nowMs    = System.currentTimeMillis();

        List<Long> result = redisTemplate.execute(
                script,
                List.of("rl:sw:" + key),
                String.valueOf(limit),
                String.valueOf(windowMs),
                String.valueOf(tokens),
                String.valueOf(nowMs)
        );

        if (result == null || result.size() < 4) {
            return RateLimitResult.allow(limit, limit);
        }

        boolean allowed    = result.get(0) == 1L;
        long    remaining  = result.get(1);
        long    limitVal   = result.get(2);
        long    retryAfter = result.get(3);

        return new RateLimitResult(allowed, remaining, limitVal, retryAfter);
    }
}
