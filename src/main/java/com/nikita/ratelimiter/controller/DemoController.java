package com.nikita.ratelimiter.controller;

import com.nikita.ratelimiter.policy.PolicyResolver;
import com.nikita.ratelimiter.policy.RatePolicy;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Demo", description = "Rate-limited demo endpoints")
public class DemoController {

    private static final String[] QUOTES = {
        "The best time to plant a tree was 20 years ago. The second best time is now.",
        "In theory, theory and practice are the same. In practice, they are not.",
        "It works on my machine.",
        "There are only two hard things in computer science: cache invalidation and naming things.",
        "Simplicity is the soul of efficiency.",
        "First, solve the problem. Then, write the code.",
        "Premature optimization is the root of all evil.",
        "Any fool can write code that a computer can understand."
    };

    private int quoteIndex = 0;

    private final PolicyResolver policyResolver;

    public DemoController(PolicyResolver policyResolver) {
        this.policyResolver = policyResolver;
    }

    @GetMapping("/ping")
    @Operation(
        summary = "Ping",
        description = "Simple health-check endpoint protected by the rate limiter.",
        responses = {
            @ApiResponse(responseCode = "200", description = "Pong"),
            @ApiResponse(responseCode = "429", description = "Rate limit exceeded")
        }
    )
    public ResponseEntity<Map<String, Object>> ping(
            @Parameter(description = "API key (determines rate limit policy)")
            @RequestHeader(value = "X-API-Key", required = false) String apiKey) {

        return ResponseEntity.ok(Map.of(
                "message", "pong",
                "timestamp", Instant.now().toString(),
                "key", apiKey != null ? apiKey : "anonymous"
        ));
    }

    @GetMapping("/quote")
    @Operation(
        summary = "Random quote",
        description = "Returns a rotating engineering quote. Rate-limited.",
        responses = {
            @ApiResponse(responseCode = "200", description = "A quote"),
            @ApiResponse(responseCode = "429", description = "Rate limit exceeded")
        }
    )
    public ResponseEntity<Map<String, String>> quote() {
        String q = QUOTES[quoteIndex % QUOTES.length];
        quoteIndex++;
        return ResponseEntity.ok(Map.of("quote", q));
    }

    @GetMapping("/limits")
    @Operation(
        summary = "Show caller's rate-limit policy",
        description = "Returns the resolved policy for the X-API-Key header sent with this request.",
        responses = {
            @ApiResponse(responseCode = "200", description = "Current policy")
        }
    )
    public ResponseEntity<Map<String, Object>> limits(
            @Parameter(description = "API key to inspect")
            @RequestHeader(value = "X-API-Key", required = false) String apiKey) {

        RatePolicy policy = policyResolver.resolve(apiKey);
        return ResponseEntity.ok(Map.of(
                "key",           apiKey != null ? apiKey : "anonymous",
                "limit",         policy.limit(),
                "windowSeconds", policy.windowSeconds(),
                "burst",         policy.burst()
        ));
    }
}
