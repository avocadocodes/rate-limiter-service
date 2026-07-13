import http from "k6/http";
import { check, sleep } from "k6";
import { Counter, Rate } from "k6/metrics";

// ---------------------------------------------------------------------------
// Configuration
// ---------------------------------------------------------------------------

const BASE_URL   = __ENV.BASE_URL   || "http://localhost:8080";
const API_KEY    = __ENV.API_KEY    || "demo";
// The configured limit for the "demo" key is 5 req / 10s (see application.yml).
// We fire well above that — 30 VUs for 30 seconds — to force 429s.
const LIMIT      = parseInt(__ENV.LIMIT   || "5");
const WINDOW_SEC = parseInt(__ENV.WINDOW  || "10");
// Acceptable overshoot: up to 2× the limit per window due to in-flight concurrency
const TOLERANCE  = 2;

// ---------------------------------------------------------------------------
// k6 options
// ---------------------------------------------------------------------------

export const options = {
    vus:      30,
    duration: "30s",
    thresholds: {
        // Virtually all requests must complete (network errors are a failure)
        http_req_failed: ["rate<0.01"],
        // Most responses must be either 200 or 429 — no unexpected 5xx
        "checks{type:status_valid}": ["rate>0.99"],
    },
};

// ---------------------------------------------------------------------------
// Custom metrics
// ---------------------------------------------------------------------------

const allowedCounter = new Counter("rl_allowed");
const blockedCounter = new Counter("rl_blocked");
const unexpectedCounter = new Counter("rl_unexpected");

// ---------------------------------------------------------------------------
// Main VU loop
// ---------------------------------------------------------------------------

export default function () {
    const res = http.get(`${BASE_URL}/api/v1/ping`, {
        headers: { "X-API-Key": API_KEY },
        tags:    { name: "ping" },
    });

    const statusValid = res.status === 200 || res.status === 429;
    check(res, {
        "status is 200 or 429": () => statusValid,
        "200 has X-RateLimit headers": () =>
            res.status !== 200 ||
            (res.headers["X-Ratelimit-Remaining"] !== undefined &&
             res.headers["X-Ratelimit-Limit"]     !== undefined),
        "429 has Retry-After": () =>
            res.status !== 429 ||
            res.headers["Retry-After"] !== undefined,
    }, { type: "status_valid" });

    if (res.status === 200) {
        allowedCounter.add(1);
    } else if (res.status === 429) {
        blockedCounter.add(1);
    } else {
        unexpectedCounter.add(1);
    }

    // No sleep: we intentionally saturate the rate limiter
}

// ---------------------------------------------------------------------------
// End-of-test summary assertion
// ---------------------------------------------------------------------------

export function handleSummary(data) {
    const totalAllowed  = data.metrics["rl_allowed"]     ? data.metrics["rl_allowed"].values.count     : 0;
    const totalBlocked  = data.metrics["rl_blocked"]     ? data.metrics["rl_blocked"].values.count     : 0;
    const totalUnexpected = data.metrics["rl_unexpected"] ? data.metrics["rl_unexpected"].values.count  : 0;

    const durationSec   = 30;
    const windows       = durationSec / WINDOW_SEC;
    const maxAllowed    = windows * LIMIT * TOLERANCE;

    const withinTolerance = totalAllowed <= maxAllowed;

    console.log("=== Rate Limiter Load Test Summary ===");
    console.log(`  Allowed  (200): ${totalAllowed}`);
    console.log(`  Blocked  (429): ${totalBlocked}`);
    console.log(`  Unexpected:     ${totalUnexpected}`);
    console.log(`  Max expected allowed (limit=${LIMIT}/window × ${windows} windows × ${TOLERANCE}x tolerance): ${maxAllowed}`);
    console.log(`  Within tolerance: ${withinTolerance ? "YES ✓" : "NO ✗"}`);

    if (!withinTolerance) {
        console.error(`FAIL: ${totalAllowed} allowed requests exceeded tolerance of ${maxAllowed}`);
    }

    return {
        stdout: JSON.stringify({
            allowed:           totalAllowed,
            blocked:           totalBlocked,
            unexpected:        totalUnexpected,
            withinTolerance:   withinTolerance,
            maxAllowedEstimate: maxAllowed,
        }, null, 2),
    };
}
