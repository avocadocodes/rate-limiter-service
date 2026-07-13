package com.nikita.ratelimiter.policy;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.Map;

@ConfigurationProperties(prefix = "ratelimiter")
public record RateLimiterProperties(
        @DefaultValue("token-bucket") String algorithm,
        PolicyConfig defaultPolicy,
        @DefaultValue Map<String, PolicyConfig> keyPolicies
) {
    public record PolicyConfig(
            @DefaultValue("100") long limit,
            @DefaultValue("60") long windowSeconds,
            @DefaultValue("100") long burst
    ) {}
}
