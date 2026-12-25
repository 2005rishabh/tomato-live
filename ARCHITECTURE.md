# ARCHITECTURE.md — Tomato Live

## 1. System Architecture

Tomato Live is a **modular monolith** built with **Java 21** and **Spring Boot 4.2.1**. PostgreSQL is the durable source of truth for orders, payments, actors, offers, delay assessments, and outbox jobs; Redis handles high-frequency geospatial rider tracking and 60-second online presence TTLs; Gemini provides grounded natural-language support strictly through four read-only, order-scoped backend tools.

```mermaid
flowchart TB
    Clients["Customers / Restaurants / Riders / Evaluator"] --> API["Spring Boot REST + SSE API"]
    Pay["Payment Provider"] -->|"POST /api/payments/webhook (HMAC-SHA256)"| API

    subgraph App["Tomato Live Modular Monolith"]
        Auth["auth/ (JWT + Role/Ownership)"]
        Actor["actor/ (Profiles + Eval Hook)"]
        Order["order/ (State Machine + Idempotency)"]
        Payment["payment/ (Raw-body HMAC + Replay Guard)"]
        Dispatch["dispatch/ (Outbox Worker + Offers)"]
        Tracking["tracking/ (Redis GEO + ETA + SSE)"]
        Support["support/ (Gemini Tools + Delay Classifier)"]
    end

    API --> Auth
    Auth --> Actor
    Auth --> Order
    Auth --> Dispatch
    Auth --> Tracking
    Auth --> Support
    API --> Payment

    Order --> PG[("PostgreSQL (Neon 18)")]
    Actor --> PG
    Payment --> PG
    Dispatch --> PG
    Support --> PG

    Tracking --> Redis[("Redis (Upstash TLS)")]
    Dispatch --> Redis
    Actor -->|"Seed riders"| Redis
    Support -->|"Allowlisted function calls"| Gemini["Gemini API (gemini-3.5-flash-lite)"]
```

### Top-level package layout
Exactly eight domain packages under `com.tomato`:
- `auth/` — Single `OncePerRequestFilter` (`JwtAuthenticationFilter`), JJWT (`jjwt-gson`), BCrypt, role matrix, ownership checks.
- `actor/` — Customer, restaurant, and rider entities/services plus flag-gated `POST /api/eval/actors`.
- `order/` — Server-side pricing, canonical SHA-256 request hashing, atomic idempotency, explicit lifecycle state machine, and `order_events` history.
- `payment/` — Raw-byte webhook endpoint, `X-Signature` parser, HMAC-SHA256 verifier, constant-time compare, timestamp tolerance, and `webhook_events` replay guard.
- `dispatch/` — Transactional outbox (`FOR UPDATE SKIP LOCKED`), `AFTER_COMMIT` wake-up + 250 ms polling safety net, expanding-radius Redis GEO discovery, offer expiry/retry, and atomic offer acceptance.
- `tracking/` — Non-transactional location ingestion, Redis GEO/hash/60s online TTL, Haversine ETA estimation, and `SseEmitter` registry for `GET /api/orders/{id}/track`.
- `support/` — Four read-only order-scoped tools, bounded Gemini `RestClient` tool-calling loop, deterministic delay evidence/classifier, and safe factual fallbacks.
- `common/` — Consistent `ErrorResponse`, `GlobalExceptionHandler`, and `/api/health`.

---

## 2. Data Model

Managed exclusively via Flyway migrations `V1`–`V5` (`spring.jpa.hibernate.ddl-auto=validate`, `open-in-view=false`).

```mermaid
erDiagram
    users ||--o| customers : "user_id"
    users ||--o| restaurants : "user_id"
    users ||--o| riders : "user_id"
    customers ||--o{ orders : "customer_id"
    restaurants ||--o{ orders : "restaurant_id"
    riders ||--o{ orders : "rider_id (nullable)"
    customers ||--o{ idempotency_keys : "customer_id"
    orders ||--o| idempotency_keys : "order_id (deferred FK)"
    orders ||--o{ order_events : "order_id"
    orders ||--o{ payments : "order_id"
    orders ||--o{ rider_offers : "order_id"
    riders ||--o{ rider_offers : "rider_id"
    orders ||--o{ dispatch_attempts : "order_id"
    riders ||--o{ dispatch_attempts : "rider_id"
    orders ||--o{ order_delay_assessments : "order_id"
```

Standalone operational tables:
- `webhook_events` — unique index `uq_webhook_provider_event (provider_event_id)` for exact-once webhook processing.
- `outbox_events` — durable async job table with `jsonb` payload, `attempts`, `available_at`, `lease_until`, `last_error`, `processed_at`, and partial indexes `ix_outbox_pending_available` (`WHERE status = 'PENDING'`) and `ix_outbox_processing_lease` (`WHERE status = 'PROCESSING'`).

### Critical database constraints & indexes
- `ck_rider_capacity`: `capacity >= 0 AND active_orders >= 0 AND active_orders <= capacity`.
- `uq_idempotency_customer_key`: unique `(customer_id, idempotency_key)` with `fk_idempotency_keys_order` declared `DEFERRABLE INITIALLY DEFERRED` so idempotency claim and order insert happen atomically in one transaction.
- `uq_rider_offers_pending_order_rider`: **partial** unique index `ON rider_offers (order_id, rider_id) WHERE status = 'PENDING'` — blocks duplicate simultaneous pending offers while preserving offer history so riders can be re-offered later once all other candidates are exhausted.
- `ck_outbox_events_status`: `('PENDING', 'PROCESSING', 'PROCESSED', 'FAILED')`.
- `ck_order_delay_assessments_reason`: `('RESTAURANT_PREP_DELAY', 'NO_RIDER_AVAILABLE', 'RIDER_TRANSIT_DELAY', 'PAYMENT_PENDING', 'ON_TIME', 'UNKNOWN')`.

### Redis data structures
| Key | Type | TTL | Purpose |
|---|---|---|---|
| `riders:geo` | Geo Set | — | Rider coordinates `(lng, lat)` for expanding-radius dispatch discovery |
| `rider:loc:<riderId>` | Hash | — | Latest `lat`, `lng`, `updated_at` |
| `rider:online:<riderId>` | String (`"1"`) | `60s` | Online presence flag; refreshed on every valid ping |

---

## 3. Core Correctness & Concurrency Design

1. **Fixed global lock order:** Every code path locking both an order and a rider (`acceptOfferAtomically`, capacity release in `OrderService.updateOrderStatus`) locks **order row first, rider row second** (`SELECT ... FOR UPDATE`). Prevents deadlocks by construction.
2. **Idempotent order creation:** `INSERT INTO idempotency_keys ... ON CONFLICT (customer_id, idempotency_key) DO NOTHING RETURNING id` — never check-then-insert. Reused keys compare canonical SHA-256 request hashes (same hash returns original order; different hash returns `409 Conflict`).
3. **Raw-body webhook verification:** `PaymentWebhookController` receives verbatim `byte[]` before any JSON parsing. `WebhookSignatureVerifier` validates `X-Signature` syntax, bounded timestamp tolerance (`300s`), and HMAC-SHA256 over `UTF8("<t>.") || rawBody` using `MessageDigest.isEqual`. Amounts are compared with `BigDecimal.compareTo()`.
4. **Transactional outbox:** Marking an order `ACCEPTED -> READY` enqueues `ORDER_READY` in the same DB transaction. Workers claim rows atomically via `FOR UPDATE SKIP LOCKED` + `UPDATE ... RETURNING o.*`, commit before performing Redis I/O, expire/recover abandoned `PROCESSING` leases, retry with exponential backoff, and wake immediately via `AFTER_COMMIT` with a `250 ms` polling safety net.
5. **No DB locks during external/network I/O:** Redis GEO discovery, Redis online freshness checks, and Gemini HTTP calls always execute outside database row locks.
6. **Exact-once capacity accounting:** `active_orders` increments once on atomic offer acceptance (`now < expires_at`, `READY`, unassigned, `active_orders < capacity`). It decrements exactly once on `PICKED_UP -> DELIVERED` or eligible `READY -> CANCELLED`, guarded by the persisted `orders.capacity_released` boolean.
7. **Grounded AI support & delay classification:** Four read-only tool methods (`getOrderDetails`, `getOrderTimeline`, `getRiderLocation`, `getDelayEvidence`) are bound strictly to the pre-authorized `order_id`. `GeminiRestClient` enforces a tool allowlist, HTTP timeouts, and a bounded tool-call loop (`max-tool-calls: 4`). `verified_facts` is always populated by the backend, hallucinated evidence IDs are filtered out, and missing evidence or Gemini outages return safe factual fallbacks.

---

## 4. Key Trade-offs

| Decision | Choice made | Alternative considered | Why |
|---|---|---|---|
| Deployment architecture | Modular monolith (8 packages) | Microservices | Lower operational complexity, ACID transactions across orders/payments/offers/outbox, faster 5-day delivery. |
| Async dispatch queue | PostgreSQL transactional outbox | Kafka / RabbitMQ | Avoids dual-write inconsistency and extra broker infrastructure; `FOR UPDATE SKIP LOCKED` handles multi-worker claiming cleanly. |
| Location storage | Redis GEO + hash + 60s TTL | Storing every 5s ping in PostgreSQL | Keeps write amplification off PostgreSQL and provides automatic presence expiry. |
| Gemini tool calling | Spring `RestClient` + explicit `functionDeclarations` | Spring AI auto-configured `ChatClient` | Keeps startup independent of `GEMINI_API_KEY`, gives strict control over allowlist/loop cap/timeouts, and is cleanly testable with `MockRestServiceServer`. |
| ETA estimation | Haversine distance estimate | External road-routing API | Zero extra API keys/cost; explicitly labeled `haversine_distance_estimate` and returns `null`/`unavailable` when coordinates or freshness are missing. |
| Free-tier hosting | Render Free + Neon Free + Upstash Free (sleep on idle) | Always-on paid instances / UptimeRobot 24/7 | Zero cost; avoids exhausting Neon's 100 CU-hr/month limit from continuous background outbox polling. First request after idle wakes in ~30–60s. |
| Deferred scope | Excluded rate limiting, surge, batching, admin AI, frontend | Building all extras early | Prioritizes correctness invariants, concurrency tests, live deployment, and contract fidelity first. |
