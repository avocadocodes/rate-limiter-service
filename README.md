# Rate Limiter Service

A distributed API rate-limiting service built as a classic system-design exercise. It enforces per-API-key request quotas across multiple application instances using Redis as the shared state store, with two selectable algorithms and sub-millisecond overhead per request.

**Live demo:** https://rate-limiter-service-x64a.onrender.com — open it and hit **Run** to watch the limiter allow the budget then return `429`.
*(free-tier hosting sleeps when idle; the first request takes ~40s to wake it)*

![Rate limiter demo — allowed requests turn green, throttled requests return 429](docs/demo.png)

*The bundled demo page: fire a burst on one API key and watch the limiter allow the budget (green) then reject the rest with `429` (red). Run it with `docker compose up`.*

---

## Problem Statement

Any public-facing API needs protection from:

- **Abusive clients** hammering endpoints in a tight loop
- **Runaway automation** that ignores backoff
- **Unequal resource consumption** — one heavy user crowding out everyone else
- **Cascading overload** — one slow downstream dragging all traffic

A naïve in-memory counter fails the moment you scale to two app instances: each instance keeps its own counter and the real limit is silently doubled. The solution is shared state in Redis with atomic operations.

---

## Architecture

```
                      ┌─────────────────────────────────────────────────────┐
                      │  Load Balancer / API Gateway                         │
                      └──────────────────┬──────────────────────────────────┘
                                         │  X-API-Key: <key>
                         ┌───────────────┼───────────────┐
                         │               │               │
                    ┌────▼────┐    ┌─────▼───┐    ┌─────▼───┐
                    │  App 1  │    │  App 2  │    │  App 3  │
                    │  :8080  │    │  :8081  │    │  :8082  │
                    └────┬────┘    └─────┬───┘    └─────┬───┘
                         │               │               │
                         │   RateLimitFilter (Order=1)   │
                         │   ↓ resolves policy            │
                         │   ↓ calls RateLimiter.tryConsume()
                         │               │               │
                         └───────────────┼───────────────┘
                                         │  Lua script (atomic)
                                         ▼
                              ┌─────────────────────┐
                              │   Redis 7             │
                              │                       │
                              │  rl:tb:<key>:tokens   │  token-bucket state
                              │  rl:sw:<key>:<window> │  sliding-window counters
                              └─────────────────────┘
                                         │
                         ┌───────────────┼───────────────┐
                         │               │               │
                    ┌────▼────┐    ┌─────▼───┐    ┌─────▼───┐
                    │ /ping   │    │ /quote  │    │ /limits │
                    └─────────┘    └─────────┘    └─────────┘
```

Every app instance shares the same Redis. When a request arrives, the filter executes a Lua script that atomically reads and updates the bucket in Redis, then either allows or denies the request. No instance can "win" a race because the Lua script runs as a single atomic command.

---

## The Two Algorithms

### Token Bucket

Each API key gets a bucket with a fixed capacity (the burst limit). Tokens refill at a constant rate (capacity / window). Each request consumes one token.

```
Capacity = 10, refill = 10 tokens / 60s  →  ~1 token every 6 seconds

t=0s:   bucket=10,  request → allowed, bucket=9
t=0s:   bucket=9,   request → allowed, bucket=8
... (10 rapid requests in 1 second)
t=1s:   bucket=0,   request → DENIED  (retry in ~6s)
t=7s:   bucket=1,   request → allowed (1 token refilled)
```

**Strengths:**
- Handles legitimate bursts gracefully (a user who hasn't called in a while gets a full burst)
- Smooth rate enforcement over time
- Simple retry logic: deny until the next token refills

**Weaknesses:**
- State is two values per key (tokens + last refill time), so the math for "time until next token" requires a small calculation

### Sliding Window Counter

Maintains a counter for the current fixed time window and the previous one. At any point in time, the estimated request count is:

```
estimate = current_count + previous_count × (1 - elapsed_fraction)
```

where `elapsed_fraction` is how far through the current window we are.

```
Window = 60s, limit = 10

At t=45s into the current window (elapsed_fraction = 0.75):
  current_count = 6,  previous_count = 8
  estimate = 6 + 8 × (1 - 0.75) = 6 + 2 = 8  →  2 remaining
```

**Strengths:**
- Eliminates the fixed-window "boundary spike" (a burst at XX:59 + XX:00 can't exceed 2× the limit)
- Very storage-efficient: two integers per key
- Predictable: the window always contains the last N seconds of traffic

**Weaknesses:**
- The sliding estimate is a weighted approximation; a very uneven distribution within the previous window can produce a slightly off estimate (in practice the error is small)
- Burst handling is less flexible than a token bucket

### Choosing an Algorithm

| | Token Bucket | Sliding Window |
|---|---|---|
| **Burst tolerance** | High — unused capacity accumulates | Low — no accumulated credit |
| **Smoothness** | Good | Excellent |
| **Storage** | 2 values per key | 2 integers per key |
| **Best for** | Interactive APIs, mobile clients | Strict throughput caps, webhooks |

Select via `ratelimiter.algorithm` in `application.yml` or the `RATELIMITER_ALGORITHM` environment variable.

---

## Why Redis + Lua for Atomic Distributed Limiting

### The Read-Modify-Write Race

Without atomicity, a distributed rate limiter is broken:

```
Instance A:  GET tokens=1  →  compute new=0  →  (not yet written)
Instance B:  GET tokens=1  →  compute new=0  →  SET tokens=0   ← B allowed
Instance A:                                   →  SET tokens=0   ← A allowed too
```

Both requests consumed the same token. Two requests went through when only one should have. Under load this race is not theoretical — it happens constantly.

### Why Lua Solves It

Redis executes Lua scripts atomically. From Redis's perspective, the entire script is a single command: no other client can execute between the script's reads and writes.

```lua
-- Runs atomically in Redis — no other client interleaves here
local tokens = redis.call("GET", tokens_key)
-- ... compute new value ...
redis.call("SET", tokens_key, new_value)
return {allowed, remaining, retry_after}
```

This is equivalent to a single-key database transaction, without the overhead of Redis WATCH/MULTI/EXEC (which requires a round-trip per attempted transaction and retries on contention). Lua scripts are simpler, faster, and perfectly suited for this pattern.

---

## Response Headers

Every rate-limited response — allowed or denied — includes:

| Header | Meaning |
|--------|---------|
| `X-RateLimit-Limit` | Configured maximum requests for this key |
| `X-RateLimit-Remaining` | Requests left in the current window/bucket |
| `X-RateLimit-Reset` | Unix timestamp when the limit resets |
| `Retry-After` | Seconds until the client may retry (only on 429) |

---

## Per-Key Policies

Limits are configured in `application.yml` under `ratelimiter.key-policies`. Any key not explicitly listed uses the `default-policy`.

```yaml
ratelimiter:
  default-policy:
    limit: 10
    window-seconds: 60
    burst: 10
  key-policies:
    premium-key-001:
      limit: 100
      window-seconds: 60
      burst: 100
    trial-key-999:
      limit: 3
      window-seconds: 60
      burst: 3
    demo:
      limit: 5
      window-seconds: 10
      burst: 5
```

The `X-API-Key` request header selects the policy. Missing or unrecognised keys fall back to the default.

---

## Running Locally

### Docker Compose (recommended)

```bash
docker compose up --build
```

This starts Redis 7 and the application. The app waits for Redis to be healthy before starting.

Endpoints:
- Demo page: http://localhost:8080/
- Ping: http://localhost:8080/api/v1/ping
- Swagger UI: http://localhost:8080/swagger-ui.html
- Prometheus metrics: http://localhost:8080/actuator/prometheus

### Switch algorithm to sliding window

```bash
RATELIMITER_ALGORITHM=sliding-window docker compose up --build
```

---

## curl Examples

### Successful request

```bash
curl -i -H "X-API-Key: demo" http://localhost:8080/api/v1/ping
```

```
HTTP/1.1 200 OK
X-RateLimit-Limit: 5
X-RateLimit-Remaining: 4
X-RateLimit-Reset: 1720000015

{"message":"pong","timestamp":"2024-07-03T12:00:05Z","key":"demo"}
```

### After the limit is exhausted

```bash
for i in {1..6}; do curl -si -H "X-API-Key: demo" http://localhost:8080/api/v1/ping | head -1; done
```

```
HTTP/1.1 200 OK
HTTP/1.1 200 OK
HTTP/1.1 200 OK
HTTP/1.1 200 OK
HTTP/1.1 200 OK
HTTP/1.1 429 Too Many Requests
```

```bash
curl -i -H "X-API-Key: demo" http://localhost:8080/api/v1/ping
```

```
HTTP/1.1 429 Too Many Requests
Retry-After: 9
X-RateLimit-Limit: 5
X-RateLimit-Remaining: 0
X-RateLimit-Reset: 1720000019

{"error":"Too Many Requests","retryAfterSeconds":9,"limit":5}
```

### Check your policy

```bash
curl -H "X-API-Key: premium-key-001" http://localhost:8080/api/v1/limits
```

```json
{"key":"premium-key-001","limit":100,"windowSeconds":60,"burst":100}
```

---

## Running Tests (no Redis needed)

```bash
mvn test
```

Tests activate the `test` Spring profile, which:
1. Excludes all Redis auto-configuration
2. Wires an in-memory `RateLimiter` backed by the pure-Java `TokenBucket`
3. Runs against MockMvc — no server, no network

---

## Observability

Prometheus metrics are exposed at `/actuator/prometheus`:

```
ratelimiter_requests_total{key="demo",outcome="allowed"} 47.0
ratelimiter_requests_total{key="demo",outcome="blocked"} 12.0
ratelimiter_requests_total{key="trial-key-999",outcome="blocked"} 8.0
```

---

## Load Test Results

Measured with k6 (30 virtual users, 30s) hammering a single API key whose limit
was 5 requests/window — i.e. deliberately firing many orders of magnitude over
the allowance — against the app + Redis in Docker on a development laptop.

| Metric | Value |
|--------|-------|
| Total requests handled | 1,542,624 (~51,400 req/s sustained) |
| Allowed (200) | 19 |
| Blocked (429) | 1,542,605 |
| Over-allow beyond limit + tolerance | 0 |

Under ~51k req/s of concurrent traffic across 30 VUs, the Redis + Lua limiter
allowed only the configured budget (19, within the limit×windows×tolerance
ceiling of 30) and correctly rejected every other request with `429` — no
over-allow despite the concurrency, which is the whole point of doing the
check-and-decrement atomically in a Lua script rather than a client-side
read-modify-write.

See [loadtest/README.md](loadtest/README.md) for instructions.

---

## Project Structure

```
src/main/java/com/nikita/ratelimiter/
├── RateLimiterApplication.java
├── algorithm/
│   ├── TokenBucket.java           pure Java, clock-injectable
│   ├── InMemoryRateLimiter.java   test profile only
│   ├── RedisTokenBucketLimiter.java   Redis + Lua, token-bucket
│   └── RedisSlidingWindowLimiter.java Redis + Lua, sliding-window
├── config/
│   ├── RateLimiterConfig.java     Spring wiring, profile-aware
│   └── RedisConfig.java
├── controller/
│   └── DemoController.java        /ping, /quote, /limits
├── filter/
│   └── RateLimitFilter.java       servlet filter, Order=1
├── metrics/
│   └── RateLimiterMetrics.java    Micrometer counters
├── model/
│   ├── RateLimiter.java           interface
│   └── RateLimitResult.java       record
└── policy/
    ├── PolicyResolver.java
    ├── RateLimiterProperties.java  @ConfigurationProperties
    └── RatePolicy.java             record
```
