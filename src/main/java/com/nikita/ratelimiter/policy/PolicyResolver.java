package com.nikita.ratelimiter.policy;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;

/**
 * Resolves an API key to its {@link RatePolicy}.
 *
 * Resolution order:
 *   1. exact match in {@code ratelimiter.key-policies}
 *   2. {@code ratelimiter.default-policy}
 */
@Component
public class PolicyResolver {

    private final RatePolicy defaultPolicy;
    private final Map<String, RatePolicy> keyPolicies;

    public PolicyResolver(RateLimiterProperties props) {
        this.defaultPolicy = toPolicy(props.defaultPolicy());
        this.keyPolicies = buildKeyPolicies(props.keyPolicies());
    }

    public RatePolicy resolve(String apiKey) {
        return Optional.ofNullable(apiKey)
                .map(keyPolicies::get)
                .orElse(defaultPolicy);
    }

    private Map<String, RatePolicy> buildKeyPolicies(Map<String, RateLimiterProperties.PolicyConfig> raw) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        var result = new java.util.HashMap<String, RatePolicy>(raw.size());
        raw.forEach((k, v) -> result.put(k, toPolicy(v)));
        return Map.copyOf(result);
    }

    private RatePolicy toPolicy(RateLimiterProperties.PolicyConfig cfg) {
        return new RatePolicy(cfg.limit(), cfg.windowSeconds(), cfg.burst());
    }
}
