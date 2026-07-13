# Load Test

Uses [k6](https://k6.io) to saturate the rate limiter and confirm that the 429
responses kick in correctly.

## Prerequisites

The application must be running with Redis. The quickest way:

```bash
cd ..
docker compose up -d
```

Wait for the app health check to pass:

```bash
docker compose ps
```

## Run with Docker (no local k6 install needed)

```bash
docker run --rm -i \
  --network host \
  grafana/k6 run - < ratelimit-test.js
```

Override the target URL or API key:

```bash
docker run --rm -i \
  --network host \
  -e BASE_URL=http://localhost:8080 \
  -e API_KEY=demo \
  -e LIMIT=5 \
  -e WINDOW=10 \
  grafana/k6 run - < ratelimit-test.js
```

## Run with local k6

```bash
k6 run ratelimit-test.js
```

## What it measures

- Fires 30 virtual users for 30 seconds at `/api/v1/ping` with API key `demo`
- The `demo` key has a policy of 5 requests per 10 seconds
- The script counts 200 (allowed) and 429 (blocked) responses
- Asserts that allowed count stays within `(limit × windows × 2)` tolerance
- Asserts that every response is either 200 or 429 (no 5xx)

## Load test results

*(numbers filled after k6 run)*

| Metric | Value |
|--------|-------|
| Total requests | — |
| Allowed (200) | — |
| Blocked (429) | — |
| Within tolerance | — |
| p95 response time | — |
