package com.nikita.ratelimiter.config;

import com.nikita.ratelimiter.algorithm.InMemoryRateLimiter;
import com.nikita.ratelimiter.algorithm.RedisTokenBucketLimiter;
import com.nikita.ratelimiter.algorithm.RedisSlidingWindowLimiter;
import com.nikita.ratelimiter.model.RateLimiter;
import com.nikita.ratelimiter.policy.PolicyResolver;
import com.nikita.ratelimiter.policy.RateLimiterProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.RedisTemplate;

import java.time.Clock;

@Configuration
@EnableConfigurationProperties(RateLimiterProperties.class)
public class RateLimiterConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    // -----------------------------------------------------------------------
    // Test profile: in-memory limiter (no Redis needed)
    // -----------------------------------------------------------------------

    @Bean
    @Profile("test")
    public RateLimiter inMemoryRateLimiter(PolicyResolver policyResolver, Clock clock) {
        return new InMemoryRateLimiter(policyResolver, clock);
    }

    // -----------------------------------------------------------------------
    // Production: Redis-backed limiters (active when not in test profile)
    // -----------------------------------------------------------------------

    @Bean
    @Profile("!test")
    @ConditionalOnProperty(name = "ratelimiter.algorithm", havingValue = "token-bucket", matchIfMissing = true)
    public RateLimiter redisTokenBucketLimiter(RedisTemplate<String, String> redisTemplate,
                                               PolicyResolver policyResolver) {
        return new RedisTokenBucketLimiter(redisTemplate, policyResolver);
    }

    @Bean
    @Profile("!test")
    @ConditionalOnProperty(name = "ratelimiter.algorithm", havingValue = "sliding-window")
    public RateLimiter redisSlidingWindowLimiter(RedisTemplate<String, String> redisTemplate,
                                                 PolicyResolver policyResolver) {
        return new RedisSlidingWindowLimiter(redisTemplate, policyResolver);
    }
}
