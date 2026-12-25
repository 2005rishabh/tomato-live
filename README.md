# Tomato Live

Real-time food-delivery, rider dispatch, live SSE tracking, and grounded AI support backend built as a **Java 21 / Spring Boot 4.2.1 modular monolith** backed by **PostgreSQL** and **Redis**.

> **Live deployment:** `https://tomato-live-j338.onrender.com` | Swagger UI: `https://tomato-live-j338.onrender.com/docs` | Health: `https://tomato-live-j338.onrender.com/api/health`
>
> **Deployment note:** This service runs on free-tier infrastructure (**Render Free** + **Neon PostgreSQL Free** + **Upstash Redis Free**). After 15 minutes of inactivity, Render sleeps the container and Neon scales compute to zero, so the first request may take ~30–60 seconds to respond. If the initial request times out or is slow, please retry `GET /api/health` once — the application wakes automatically and subsequent requests run at normal speed.

## Architecture

```mermaid
flowchart LR
    Client["Customer / Restaurant / Rider"] --> API["Spring Boot REST + SSE API"]
    Payment["Payment Provider"] -->|"POST /api/payments/webhook (HMAC)"| API
    API --> PG[("PostgreSQL (Source of Truth + Outbox)")]
    API --> Redis[("Redis (GEO + Latest Location + 60s TTL)")]
    Outbox["Outbox Worker (250ms poll + AFTER_COMMIT)"] --> PG
    Outbox --> Dispatch["Dispatch Service"]
    Dispatch --> Redis
    API --> Support["Support Service (Allowlisted Tools)"]
    Support --> Gemini["Gemini Function Calling API"]
```

### Package Layout
```text
com.tomato
├── auth/       # JWT (JJWT + Gson), Spring Security filter, role & ownership checks
├── actor/      # Customer, restaurant, rider entities & eval seeding hook
├── order/      # Order creation, idempotency, state machine, order events
├── payment/    # Raw-body HMAC-SHA256 webhook verification & replay protection
├── dispatch/   # Transactional outbox, GEO discovery, offers, atomic acceptance
├── tracking/   # Redis location ingestion, Haversine ETA, SSE live tracking
├── support/    # Grounded Gemini tool calling, fallback answers, delay classifier
└── common/     # Global error response, exceptions, health endpoint
```

## Quick Start (Local)

### 1. Start PostgreSQL and Redis
```bash
docker compose up -d --wait
docker compose ps
```

### 2. Configure Environment Variables
Copy `.env.example` to `.env` and populate values (never commit `.env`):

| Variable | Description | Example / Default |
|---|---|---|
| `DATABASE_URL` | PostgreSQL JDBC URL | `jdbc:postgresql://localhost:5432/tomato` |
| `DATABASE_USERNAME` | PostgreSQL username | `tomato` |
| `DATABASE_PASSWORD` | PostgreSQL password | `tomato_dev` |
| `REDIS_HOST` | Redis host | `localhost` |
| `REDIS_PORT` | Redis port | `6379` |
| `JWT_SECRET` | HS256 signing secret (≥ 32 bytes) | *(generate strong secret)* |
| `JWT_TTL_MINUTES` | JWT expiration minutes | `60` |
| `WEBHOOK_SECRET` | HMAC-SHA256 webhook secret | `whsec_aiopen_r2_test` |
| `ENABLE_EVAL_HOOKS` | Enable `POST /api/eval/actors` | `true` (evaluator) / `false` |
| `GEMINI_API_KEY` | Google AI Studio Gemini API key | *(optional; safe fallback if blank)* |
| `GEMINI_MODEL` | Gemini model name | `gemini-3.5-flash-lite` |
| `DISPATCH_POLL_MS` | Outbox poll safety-net interval | `250` |
| `DISPATCH_OFFER_TIMEOUT_SECONDS` | Rider offer validity window | `30` |
| `RIDER_LOCATION_TTL_SECONDS` | Rider online TTL in Redis | `60` |

### 3. Run & Verify
```bash
JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ./mvnw spring-boot:run
# Swagger UI: http://localhost:8080/docs
# Health:     http://localhost:8080/api/health
```

### 4. Build Docker Image
```bash
docker build -t tomato-live:latest .
docker run --rm -p 8080:8080 --env-file .env tomato-live:latest
```

## Required API Endpoints

| Method | Path | Auth | Notes |
|---|---|---|---|
| `GET` | `/api/health` | Public | Health check |
| `GET` | `/docs` | Public | Swagger UI (`springdoc-openapi` 3.2.1) |
| `POST` | `/api/eval/actors` | Flag-gated (`ENABLE_EVAL_HOOKS=true`) | Seeds PG actors + Redis GEO/hash/60s online TTL |
| `POST` | `/api/orders` | `CUSTOMER` + `Idempotency-Key` | Server-side pricing; returns `id`, `status`, `total` |
| `GET` | `/api/orders/{id}` | Participant or `ADMIN` | Order lookup |
| `POST` | `/api/orders/{id}/status` | Role-checked | Enforces state machine & payment gate |
| `POST` | `/api/payments/webhook` | `X-Signature` HMAC-SHA256 | Raw-body verification, replay protection |
| `POST` | `/api/riders/{id}/location` | Matching `RIDER` or `ADMIN` | Aliases: `lat`/`latitude`, `lng`/`lon`/`longitude` |
| `GET` | `/api/riders/{id}/offers` | Matching `RIDER` or `ADMIN` | Returns `{"offers":[{"offer_id","order_id"}]}` |
| `POST` | `/api/riders/{id}/offers/{offerId}/accept` | Matching `RIDER` or `ADMIN` | Atomic accept; `409` on expired/conflict |
| `GET` | `/api/orders/{id}/track` | Participant or `ADMIN` | SSE (`text/event-stream`) `tracking_update` events |
| `POST` | `/api/support/ask` | Owning `CUSTOMER` | Grounded Gemini tool calling + safe factual fallback |

## Key Correctness Guarantees

- **Order state machine & cancellation:** `PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED`. `PLACED -> ACCEPTED` requires `payment_status = PAID`. Cancellation: `PLACED -> CANCELLED` (`CUSTOMER`/`ADMIN`), `ACCEPTED -> CANCELLED` and `READY -> CANCELLED` (`RESTAURANT`/`ADMIN`). Repeated status calls are idempotent no-ops.
- **Idempotent order creation:** `(customer_id, idempotency_key)` is claimed atomically via PostgreSQL `INSERT ... ON CONFLICT DO NOTHING RETURNING id` inside the same transaction as order insertion. Same canonical SHA-256 request hash returns the original order; different hash returns `409 Conflict`.
- **Payment webhook:** HMAC-SHA256 over `UTF8("<t>.<raw-body>")` is verified against verbatim raw request bytes using `MessageDigest.isEqual` before JSON parsing. Enforces bounded timestamp tolerance (`300s`), exact `BigDecimal` amount comparison, and `webhook_events.provider_event_id` uniqueness.
- **Transactional outbox:** `ORDER_READY` is written atomically with `ACCEPTED -> READY`. Workers claim jobs via `FOR UPDATE SKIP LOCKED` + atomic `UPDATE ... RETURNING o.*`, commit before calling Redis, recover expired `PROCESSING` leases, and wake immediately via `AFTER_COMMIT` with a `250 ms` polling safety net.
- **Lock order & capacity:** Every path locking both an order and a rider locks **order first, rider second**. Offer history allows re-offering after other candidates are exhausted while `uq_rider_offers_pending_order_rider` prevents duplicate simultaneous pending offers. `active_orders` increments once on acceptance and decrements exactly once on `DELIVERED` or eligible `READY -> CANCELLED` via guarded `orders.capacity_released`.
- **Redis GEO & freshness:** Locations write `riders:geo`, `rider:loc:<id>`, and `rider:online:<id>` (60s TTL). Pings are never stored row-by-row in PostgreSQL. Riders without a ping for 60s are excluded from dispatch and marked stale in tracking.
- **SSE tracking & ETA:** Sends an immediate snapshot followed by live status/location updates (`event: tracking_update`). ETA uses Haversine distance (`ceil((distance_km / speed_kmh) * 60 + buffer_minutes)`) — explicitly labeled as a distance estimate, never fabricated when location or destination is unavailable.
- **Grounded AI support & delay classifier:** Four read-only, order-scoped tools (`getOrderDetails`, `getOrderTimeline`, `getRiderLocation`, `getDelayEvidence`) run through a bounded Gemini function-calling loop (`RestClient` with timeouts and allowlist enforcement). `verified_facts` is always populated by the backend; safe factual fallbacks activate if Gemini is unconfigured or unavailable. Delay assessments validate against `DelayReason` (`RESTAURANT_PREP_DELAY`, `NO_RIDER_AVAILABLE`, `RIDER_TRANSIT_DELAY`, `PAYMENT_PENDING`, `ON_TIME`, `UNKNOWN`) and filter out any hallucinated event IDs.

## Running Tests & Simulator

```bash
# Full Maven test suite (uses Java 21; Testcontainers tests require Docker)
JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ./mvnw test

# Dispatch load simulator (100 riders, 300 orders over 2 minutes)
python3 scripts/simulate_dispatch.py \
  --base-url http://localhost:8080 \
  --webhook-secret whsec_aiopen_r2_test \
  --riders 100 \
  --orders 300 \
  --duration-seconds 120
```

Sample simulator output (measured against local Docker stack: `tomato-app`, `postgres:17-alpine`, `redis:8-alpine`):
```json
{
  "elapsed_seconds": 150.16,
  "throughput_orders_per_sec": 1.99,
  "orders_created": 300,
  "webhooks_sent": 300,
  "orders_ready": 300,
  "offers_accepted": 299,
  "orders_delivered": 299,
  "timeouts": 1,
  "failures": 0,
  "dispatch_latency_p50_ms": 1999.7,
  "dispatch_latency_p95_ms": 9324.7,
  "double_assignments": 0,
  "capacity_violations": 0,
  "expired_accept_successes": 0
}
```
Outbox verification after the 10-order smoke run + 300-order stress run:
```sql
SELECT status, count(*) FROM outbox_events GROUP BY status;
--  status   | count
-- ----------+-------
--  PROCESSED |  310
```

## Test Logins & Actor Setup

There are no hardcoded passwords or pre-seeded static user accounts committed to the database. On the evaluator deployment (`ENABLE_EVAL_HOOKS=true`), mint fresh actors and JWTs for all roles with one call:

```bash
curl -X POST https://tomato-live-j338.onrender.com/api/eval/actors \
  -H "Content-Type: application/json" \
  -d '{"riders":2,"restaurants":1,"customers":1,"near":{"lat":28.4595,"lng":77.0266},"rider_capacity":2}'
```

The response returns ready-to-use `id` and `token` (JWT) values for `riders` (including `capacity`), `restaurants`, and `customers`, and seeds all riders into Redis GEO + `rider:loc:<id>` + 60-second `rider:online:<id>`. Use `Authorization: Bearer <token>` on all protected routes (and `X-Signature: t=<unix-seconds>,v1=<hex-hmac-sha256>` with `WEBHOOK_SECRET=whsec_aiopen_r2_test` on `POST /api/payments/webhook`).

## Feature Status

| Area | Status | Notes |
|---|---|---|
| Idempotent order creation (`POST /api/orders`) | Done | Atomic `INSERT ... ON CONFLICT DO NOTHING`, canonical SHA-256 hash, `409` on payload mismatch |
| Order state machine & cancellation (`POST /api/orders/{id}/status`) | Done | Explicit transition matrix, `PAID` gate before `ACCEPTED`, idempotent repeats |
| Signed payment webhook (`POST /api/payments/webhook`) | Done | Raw-body HMAC-SHA256, `MessageDigest.isEqual`, 300s tolerance, exact `BigDecimal`, replay guard |
| Transactional outbox (`FOR UPDATE SKIP LOCKED`) | Done | Atomic `UPDATE ... RETURNING`, lease recovery, `AFTER_COMMIT` wake-up + 250 ms poller |
| Rider location ingestion (`POST /api/riders/{id}/location`) | Done | All coordinate aliases, Redis GEO/hash/60s TTL, never writes pings to PG |
| Rider discovery, offers & atomic acceptance | Done | Expanding GEO radius, untried-first + re-offer fallback, `order -> rider` lock order, `409` expiry |
| Exact-once capacity release | Done | Guarded by `orders.capacity_released` on `DELIVERED` and `READY -> CANCELLED` |
| SSE tracking & ETA (`GET /api/orders/{id}/track`) | Done | `text/event-stream`, initial snapshot + live updates, Haversine ETA, explicit stale/unavailable |
| Grounded Gemini support (`POST /api/support/ask`) | Done | 4 allowlisted read-only tools, `gemini-3.5-flash-lite` via `RestClient`, safe fallback |
| Delay classification | Done | All 6 `DelayReason` enum values, deterministic evidence + validated AI output |
| Eval hook (`POST /api/eval/actors`) & Swagger (`/docs`) | Done | Flag-gated eval seeding; OpenAPI UI at `/docs` |
| Redis rate limiting, surge, batching, admin analytics, frontend | Deferred | Intentionally deferred until after mandatory evaluation scope |

## Documentation & Verification Links

- **Architecture, data model & trade-offs:** [ARCHITECTURE.md](ARCHITECTURE.md)
- **API contract:** [CONTRACT.md](CONTRACT.md)
- **Task checklist:** [TASKS.md](TASKS.md)
- **Automated suite:** `206/206` passed on host Docker (including 15 real PostgreSQL 17 & Redis 8 Testcontainers integration tests, `0` failures, `0` skipped)
- **Live public smoke test:** `python3 scripts/smoke_live.py --base-url https://tomato-live-j338.onrender.com` (verified `HTTP 200` on `/actuator/health`, `/api/health`, `/docs`, `/api/eval/actors`, webhook + duplicate replay, SSE `/track`, and live Gemini `POST /api/support/ask` with `"fallback": false`)

## AI Usage Log

- **Development assistance:** Used an AI coding agent (**Antigravity / Gemini**) iteratively task-by-task following `AGENTS.md`, `CONTRACT.md`, and `TASKS.md` to scaffold Spring Boot packages, Flyway migrations, domain services, tests, `Dockerfile`, simulator/smoke scripts, and documentation.
- **Human verification & review:** All code, security invariants (lock order, raw-body HMAC, idempotency, partial unique index, secret hygiene), local Docker builds, host Testcontainers runs (`206/206`), 100-rider/300-order stress tests, Neon PostgreSQL migrations, Upstash Redis TLS checks, and live Render smoke tests were reviewed and verified against actual outputs.
- **Caught & fixed during verification:** Detected and switched retired Gemini model `gemini-2.5-flash` to `gemini-3.5-flash-lite` after live API testing; caught and removed accidentally placed Neon credentials from `.env.example` before committing; verified Neon direct (non-pooled) endpoint for Flyway/locking; set Render's `SERVER_PORT=10000` and JVM memory flags for 512 MB free tier.
- **Runtime AI usage:** The deployed backend calls Google Gemini (`gemini-3.5-flash-lite`) via bounded function calling over 4 read-only order-scoped tools (`getOrderDetails`, `getOrderTimeline`, `getRiderLocation`, `getDelayEvidence`). Backend `verified_facts` are never copied from model output.
