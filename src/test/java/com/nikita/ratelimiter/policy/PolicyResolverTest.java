package com.nikita.ratelimiter.policy;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PolicyResolverTest {

    private PolicyResolver resolver;

    @BeforeEach
    void setUp() {
        var defaultCfg = new RateLimiterProperties.PolicyConfig(100L, 60L, 100L);
        var premiumCfg = new RateLimiterProperties.PolicyConfig(500L, 60L, 500L);
        var trialCfg   = new RateLimiterProperties.PolicyConfig(3L,   60L, 3L);

        var props = new RateLimiterProperties(
                "token-bucket",
                defaultCfg,
                Map.of("premium-key", premiumCfg, "trial-key", trialCfg)
        );

        resolver = new PolicyResolver(props);
    }

    @Test
    void returnsDefaultPolicyForUnknownKey() {
        RatePolicy policy = resolver.resolve("some-random-key");
        assertThat(policy.limit()).isEqualTo(100L);
        assertThat(policy.windowSeconds()).isEqualTo(60L);
    }

    @Test
    void returnsNamedPolicyForKnownKey() {
        RatePolicy policy = resolver.resolve("premium-key");
        assertThat(policy.limit()).isEqualTo(500L);
    }

    @Test
    void returnsLowLimitForTrialKey() {
        RatePolicy policy = resolver.resolve("trial-key");
        assertThat(policy.limit()).isEqualTo(3L);
    }

    @Test
    void returnsDefaultForNullKey() {
        RatePolicy policy = resolver.resolve(null);
        assertThat(policy.limit()).isEqualTo(100L);
    }

    @Test
    void refillRateIsCorrect() {
        RatePolicy policy = resolver.resolve("premium-key");
        // 500 requests / 60 seconds
        assertThat(policy.refillRatePerSecond()).isCloseTo(500.0 / 60.0, org.assertj.core.data.Offset.offset(0.001));
    }
}
