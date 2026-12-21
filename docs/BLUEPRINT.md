# Tomato Live: Updated Backend Engineering Blueprint

**Revision:** 21 December 2026  
**Project:** Real-time food delivery, rider dispatch and live tracking backend  
**Primary language:** Java 21  
**Architecture:** Modular monolith with a transactional outbox  
**Build window:** 5 days  
**Frontend:** Optional. The REST API and live tracking contract are the main deliverables.

This version incorporates the contract fixes, concurrency corrections and scope reductions from the engineering review. It also updates the Spring stack to a currently supported release line.

---

## 0. Executive decisions

| Topic | Decision |
|---|---|
| Application architecture | One Spring Boot deployable with clear domain packages |
| Main database | PostgreSQL, source of truth for business state |
| Fast location store | Redis GEO + hashes + 60-second online TTL |
| Async dispatch | PostgreSQL transactional outbox; no Kafka |
| Outbox response time | 250 ms poll as safety net + after-commit wake-up |
| Outbox concurrency | Atomic claim with `FOR UPDATE SKIP LOCKED`, lease and recovery |
| Rider acceptance | PostgreSQL transactions, fixed lock order, conditional updates |
| Rider offer history | Allow the same rider to receive a later offer for the same order |
| Capacity | Increment on acceptance; decrement exactly once on delivery or eligible cancellation |
| Authentication | Spring Security + one custom JWT filter; do not combine two JWT filter approaches |
| Live tracking | Server-Sent Events (SSE) |
| AI | Gemini tool calling through Spring AI; `RestClient` fallback after a one-hour limit |
| Scope | Customer, restaurant and rider entities live under one `actor` package |
| Deferred scope | No notification module, no admin AI agent, no batching before mandatory checks pass |

### Version choice checked on 21 December 2026

Use the following compatible set for a new project:

| Technology | Version line |
|---|---|
| Java | 21 |
| Spring Boot | 4.2.1 |
| Spring AI | 2.1.1 |
| springdoc-openapi | 3.2.1 |

Spring Boot 3.5.16 was the last 3.5.x open-source release, and open-source support for 3.5 ended on 30 June 2026. Spring AI 2.1.1 is built on Spring Boot 4.2.1. springdoc-openapi 3.2.1 supports Spring Boot 4.2.x. For a new project on this date, use the matched 4.2 stack rather than starting on an unsupported Boot 3.5 line.

Official version references:

- [Spring Boot 4.2.1 release](https://spring.io/blog/2026/12/17/spring-boot-4-2-1-available-now/)
- [Spring AI 2.1.1 release and Boot compatibility](https://spring.io/blog/2026/12/18/spring-ai-2-1-1-and-2-0-4-available-now/)
- [Spring Boot support status](https://github.com/spring-projects/spring-boot/wiki/Supported-Versions)
- [springdoc compatibility matrix](https://springdoc.org/faq.html)

> Spring Boot 4 changes some starter names and adopts Jackson 3. Generate the project with the Boot 4.2.1 version selected in Spring Initializr. Do not copy old Boot 3 dependency lists without checking their Boot 4 equivalents.

---

# 1. Project overview

Tomato Live is a backend platform for a food delivery company operating in one city. A customer creates an order, pays, and receives status updates. When the restaurant marks the order READY, a background worker finds the nearest eligible rider and sends a 30-second offer. If the rider does not accept in time, the system offers the order to another rider. After acceptance, the customer can track the rider through SSE and receive an updated ETA.

The platform also provides an AI support agent. Gemini understands questions, chooses backend tools, reads verified order and rider data through those tools, and generates a natural-language explanation. The AI does not query PostgreSQL or Redis directly and does not own business state.

## Main user questions

- Where is my order?
- Why is my order late?
- Has the restaurant prepared my food?
- Is a rider assigned?
- When should my order arrive?

Operations also need delay reasons that are based on actual payment, preparation, dispatch and delivery evidence.

## Target workload and rules

| Requirement | Target |
|---|---|
| Orders | 50,000 per day in one city |
| Rider location ping | Every 5 seconds |
| Rider considered offline | No ping for 60 seconds |
| Offer acceptance window | 30 seconds |
| Initial rider capacity | 2 active orders |
| Dispatch | Nearest eligible rider in a configurable radius |
| Assignment | No order can be assigned to two riders |
| Capacity | A rider cannot exceed their configured capacity |
| Tracking | SSE endpoint |
| Dispatch | Asynchronous; never run the full search in the HTTP request |
| API docs | `/docs` |

**Evaluation load:** 100 riders and 300 orders in 2 minutes, with zero double assignments and zero rider-capacity violations.

---

# 2. Technology stack

## Backend

| Technology | Purpose |
|---|---|
| Java 21 | Application language |
| Spring Boot 4.2.1 | Application framework |
| Spring Web MVC | REST controllers and SSE |
| Spring Security | Authentication and authorization |
| Spring Data JPA + Hibernate | PostgreSQL persistence |
| Spring Data Redis | Redis integration |
| Bean Validation | Request validation |
| Flyway | Versioned schema migrations |
| Spring AI 2.1.1 | Gemini integration and tool calling |
| springdoc-openapi 3.2.1 | OpenAPI and Swagger UI |
| Maven Wrapper | Reproducible builds |

## Infrastructure

| Technology | Purpose |
|---|---|
| PostgreSQL 17 | Orders, actors, payments, offers, events and outbox |
| Redis 8 | Rider GEO index, latest locations, online TTL and Pub/Sub |
| Docker | Container runtime |
| Docker Compose | Local PostgreSQL and Redis |
| GitHub | Public repository |
| GitHub Actions | Build and test workflow |

## Testing and load tools

- JUnit 5 and Mockito for unit tests.
- Testcontainers for PostgreSQL and Redis integration tests.
- Python 3 for the dispatch simulator.
- `curl`, Bruno or Postman for API checks.
- Optional k6 for HTTP load tests.

## AI stack

| Technology | Purpose |
|---|---|
| Google Gemini | Natural-language understanding, tool selection and response generation |
| Spring AI | Chat client and tool execution integration |
| Java tool methods | Controlled access to order, timeline, rider location and delay evidence |
| PostgreSQL | Verified order and event data |
| Redis | Latest rider location and online state |

Use a Gemini model name from an environment variable. Do not hardcode a model identifier in multiple classes. Check the selected model's current tool-calling support when you create the AI Studio key.

## Why PostgreSQL and Redis, not Kafka?

Kafka is not required for this five-day version. PostgreSQL provides durable outbox records and transactional state changes. Redis handles high-frequency location updates and real-time distribution. This reduces the number of services that must be deployed and debugged.

Use a transactional outbox for dispatch. Use Redis Pub/Sub only for live tracking events. Do not use Pub/Sub as the durable dispatch queue.

---

# 3. Architecture

Build a modular monolith: one deployable Spring Boot application with separate packages for each business area.

```mermaid
flowchart TD
    C[Customer API Client] --> API[Spring Boot REST API]
    R[Restaurant API Client] --> API
    D[Rider API Client] --> API
    A[Admin API Client] --> API

    API --> AUTH[JWT Authentication and Role Checks]
    AUTH --> ORDER[Order Service]
    AUTH --> PAY[Payment Service]
    AUTH --> LOC[Location Service]
    AUTH --> TRACK[Tracking Service]
    AUTH --> SUPPORT[AI Support Service]

    ORDER --> PG[(PostgreSQL)]
    PAY --> PG
    SUPPORT --> PG
    DISPATCH[Dispatch Worker] --> PG
    ORDER --> OUTBOX[Transactional Outbox]
    OUTBOX --> DISPATCH

    LOC --> REDIS[(Redis GEO / Hash / TTL)]
    TRACK --> REDIS
    TRACK --> SSE[SSE Connections]
    SSE --> C

    SUPPORT --> GEMINI[Gemini LLM]
    GEMINI --> TOOLS[Scoped Read-only Java Tools]
    TOOLS --> ORDER
    TOOLS --> TRACK
```

## Modules to implement

| Package | Responsibility | Priority |
|---|---|---|
| `auth` | JWT, password hashing, role checks | Mandatory |
| `actor` | Customer, restaurant and rider records | Mandatory |
| `order` | Order creation, state machine, order history | Mandatory |
| `payment` | Signed webhook and payment idempotency | Mandatory |
| `dispatch` | Outbox worker, rider discovery, offers and acceptance | Mandatory |
| `tracking` | Redis location, ETA and SSE | Mandatory |
| `support` | Gemini tools, customer support and delay classification | Mandatory |
| `common` | Errors, API response types, configuration and utilities | Mandatory |
| `analytics` | Admin delay summary endpoint | Optional after mandatory checks |

Do not create separate `customer`, `restaurant`, and `rider` packages for this five-day build. Do not create a notification module. Add those boundaries only if the implementation later needs them.

## Suggested package structure

```text
tomato-live/
├── src/main/java/com/tomato/
│   ├── TomatoApplication.java
│   ├── auth/
│   │   ├── config/
│   │   ├── jwt/
│   │   └── service/
│   ├── actor/
│   │   ├── controller/
│   │   ├── dto/
│   │   ├── entity/
│   │   ├── repository/
│   │   └── service/
│   ├── order/
│   │   ├── controller/
│   │   ├── dto/
│   │   ├── entity/
│   │   ├── repository/
│   │   ├── service/
│   │   └── state/
│   ├── payment/
│   │   ├── controller/
│   │   ├── entity/
│   │   ├── repository/
│   │   └── service/
│   ├── dispatch/
│   │   ├── entity/
│   │   ├── repository/
│   │   ├── service/
│   │   ├── strategy/
│   │   └── worker/
│   ├── tracking/
│   │   ├── controller/
│   │   ├── eta/
│   │   ├── redis/
│   │   ├── service/
│   │   └── sse/
│   ├── support/
│   │   ├── classifier/
│   │   ├── config/
│   │   ├── controller/
│   │   ├── dto/
│   │   ├── service/
│   │   └── tools/
│   └── common/
│       ├── config/
│       ├── exception/
│       ├── response/
│       └── util/
├── src/main/resources/
│   ├── application.yml
│   └── db/migration/
├── src/test/java/
├── simulator/dispatch_simulator.py
├── Dockerfile
├── docker-compose.yml
├── pom.xml
├── .env.example
├── .gitignore
└── README.md
```

---

# 4. Database design

PostgreSQL is the source of truth for business state. Use UUID primary keys. Use `timestamptz` for timestamps and `numeric(12,2)` or integer minor units for money. Do not use floating-point values for payment amounts.

## Core tables

| Table | Important columns |
|---|---|
| `users` | `id`, `email`, `password_hash`, `role`, `created_at` |
| `customers` | `id`, `user_id`, `name` |
| `restaurants` | `id`, `user_id`, `name`, `latitude`, `longitude` |
| `riders` | `id`, `user_id`, `capacity`, `active_orders` |
| `orders` | `id`, `customer_id`, `restaurant_id`, `rider_id`, `status`, `payment_status`, `total`, timestamps |
| `order_events` | `id`, `order_id`, `from_status`, `to_status`, `actor_id`, `created_at` |
| `payments` | `id`, `order_id`, `amount`, `status`, `provider_reference` |
| `webhook_events` | `id`, `provider_event_id`, `processed_at` |
| `idempotency_keys` | `customer_id`, `idempotency_key`, `request_hash`, `order_id`, `created_at` |
| `rider_offers` | `id`, `order_id`, `rider_id`, `status`, `expires_at`, `round_number`, `created_at` |
| `dispatch_attempts` | `id`, `order_id`, `rider_id`, `attempt_number`, `result`, `created_at` |
| `outbox_events` | `id`, `event_type`, `aggregate_id`, `payload`, `status`, `attempts`, `available_at`, `lease_until`, `processed_at` |
| `order_delay_assessments` | `id`, `order_id`, `reason`, `evidence`, `classified_at` |

## Important constraints and indexes

### 1. Idempotency key uniqueness

```sql
CREATE UNIQUE INDEX uq_idempotency_customer_key
ON idempotency_keys(customer_id, idempotency_key);
```

If `order_id` has a foreign key to `orders`, make it `DEFERRABLE INITIALLY DEFERRED` when inserting the idempotency row before the order in the same transaction. Alternatively, omit that FK and enforce creation in one transaction.

### 2. Webhook replay protection

```sql
CREATE UNIQUE INDEX uq_webhook_provider_event
ON webhook_events(provider_event_id);
```

### 3. Only one pending offer per order

```sql
CREATE UNIQUE INDEX uq_one_pending_offer_per_order
ON rider_offers(order_id)
WHERE status = 'PENDING';
```

**Do not add `UNIQUE(order_id, rider_id)` to `rider_offers`.** A rider may time out on an order and later receive a new offer if all other available riders have already been tried. Keep the attempt history in `dispatch_attempts` or multiple offer rows.

### 4. Rider capacity invariant

```sql
ALTER TABLE riders
ADD CONSTRAINT ck_rider_capacity
CHECK (
    capacity >= 0
    AND active_orders >= 0
    AND active_orders <= capacity
);
```

### 5. Outbox indexes

```sql
CREATE INDEX ix_outbox_pending_available
ON outbox_events(available_at, created_at)
WHERE status = 'PENDING';

CREATE INDEX ix_outbox_processing_lease
ON outbox_events(lease_until)
WHERE status = 'PROCESSING';
```

### 6. Useful query indexes

Add indexes for common access paths, such as:

```sql
CREATE INDEX ix_orders_customer_created
ON orders(customer_id, created_at DESC);

CREATE INDEX ix_orders_restaurant_status
ON orders(restaurant_id, status);

CREATE INDEX ix_offers_rider_status_expiry
ON rider_offers(rider_id, status, expires_at);

CREATE INDEX ix_order_events_order_created
ON order_events(order_id, created_at);
```

The exact index set should follow the queries you implement. Avoid adding indexes to every column.

## Order fields

```text
Order
-----
id
customer_id
restaurant_id
rider_id
status
payment_status
subtotal
delivery_fee
total
created_at
updated_at
estimated_delivery_at
```

The order JSON must include these exact fields:

```json
{
  "id": "ORD-101",
  "status": "PLACED",
  "total": 350.00
}
```

Additional response fields are allowed.

---

# 5. API contract

Keep the required paths and methods exactly as specified.

| Method | Endpoint | Purpose |
|---|---|---|
| `POST` | `/api/orders` | Create an order; requires `Idempotency-Key` |
| `POST` | `/api/orders/{id}/status` | Restaurant/admin updates allowed order status |
| `POST` | `/api/riders/{id}/location` | Rider location ping |
| `POST` | `/api/riders/{id}/offers/{offerId}/accept` | Accept a rider offer |
| `GET` | `/api/riders/{id}/offers` | List that rider's offers |
| `GET` | `/api/orders/{id}` | Get order details |
| `GET` | `/api/orders/{id}/track` | SSE live tracking |
| `POST` | `/api/payments/webhook` | Signed payment webhook |
| `POST` | `/api/support/ask` | AI support with verified order tools |
| `POST` | `/api/eval/actors` | Evaluation actor generator; environment-gated |
| `GET` | `/docs` | Swagger UI |

## Naming and coordinate compatibility

The evaluator may send `lat` and `lng`, while application code may use `latitude` and `longitude`. Accept both forms.

For example, on the location DTO:

- Java field `latitude`: accept JSON names `latitude` and `lat`.
- Java field `longitude`: accept JSON names `longitude`, `lng` and `lon`.

Use Jackson `@JsonAlias` for accepted input aliases. Use explicit `@JsonProperty` names or a consistent snake_case naming strategy for output contract fields. Do not assume a global naming strategy will rename every manually constructed map.

The externally tested offer response must use snake_case:

```json
{
  "offers": [
    {
      "offer_id": "OFFER-101",
      "order_id": "ORD-101"
    }
  ]
}
```

The evaluation actor request must accept:

```json
{
  "riders": 100,
  "restaurants": 10,
  "customers": 100,
  "near": {
    "lat": 28.4595,
    "lng": 77.0266
  },
  "rider_capacity": 2
}
```

## Authentication roles

```java
public enum Role {
    CUSTOMER,
    RESTAURANT,
    RIDER,
    ADMIN
}
```

| Operation | Allowed role |
|---|---|
| Create order | `CUSTOMER` |
| Read an order | Owning `CUSTOMER`, assigned `RESTAURANT`, assigned `RIDER`, or `ADMIN` as appropriate |
| Change restaurant preparation status | Owning `RESTAURANT` or `ADMIN` |
| Send rider location | That `RIDER` only |
| List rider offers | That `RIDER` only |
| Accept an offer | That `RIDER` only |
| Read city-level analytics | `ADMIN` |

Role checks are not enough. Verify the caller owns or is assigned to the requested resource.

## Error response

Use one consistent error format for validation, authorization, missing resources and conflicts:

```json
{
  "timestamp": "2026-12-21T18:00:00Z",
  "status": 409,
  "error": "CONFLICT",
  "message": "Offer has expired",
  "path": "/api/riders/1/offers/2/accept"
}
```

Recommended status codes:

- `400`: malformed request or validation error.
- `401`: missing or invalid authentication.
- `403`: authenticated but not allowed.
- `404`: resource not found or intentionally hidden for ownership protection.
- `409`: invalid state transition, duplicate key with different body, expired offer or assignment conflict.
- `429`: rate limited.
- `500`/`503`: unexpected service failure or temporary upstream failure.

---

# 6. Authentication and JWT

Use Spring Security with one JWT strategy.

**Recommended five-day choice:** JJWT plus one custom `OncePerRequestFilter` that validates the bearer token and creates the authenticated principal. Do not also configure a second custom JWT filter or OAuth2 Resource Server bearer-token flow for the same requests.

JWT claims should contain at least:

- `sub`: user ID.
- `role`: `CUSTOMER`, `RESTAURANT`, `RIDER` or `ADMIN`.
- `iat` and `exp`.

Use a strong secret from the environment. Use BCrypt or Argon2 for password hashing. Do not store plaintext passwords or tokens in the database.

Evaluation actors should receive JWTs with the correct role. Their tokens must work with the required protected endpoints.

---

# 7. Order state machine and idempotency

## State transitions

```mermaid
stateDiagram-v2
    [*] --> PLACED
    PLACED --> ACCEPTED: Payment is PAID and restaurant accepts
    ACCEPTED --> READY: Restaurant marks ready
    READY --> PICKED_UP: Assigned rider collects order
    PICKED_UP --> DELIVERED: Assigned rider completes delivery
    PLACED --> CANCELLED: Customer or admin
    ACCEPTED --> CANCELLED: Restaurant or admin
    READY --> CANCELLED: Restaurant or admin; release assignment
```

```java
public enum OrderStatus {
    PLACED,
    ACCEPTED,
    READY,
    PICKED_UP,
    DELIVERED,
    CANCELLED
}
```

Rules:

1. Payment must be `PAID` before `ACCEPTED`.
2. Only the restaurant owner can mark an order `ACCEPTED` or `READY`.
3. Only the assigned rider can mark an order `PICKED_UP` or `DELIVERED`.
4. `DELIVERED` and `CANCELLED` are terminal states.
5. Illegal transitions return `409 CONFLICT`.
6. Save every transition in `order_events`.

## Cancellation policy for this implementation

| Current status | Allowed cancellation |
|---|---|
| `PLACED` | Customer or admin |
| `ACCEPTED` | Restaurant or admin |
| `READY` | Restaurant or admin; close pending offers and release an assigned rider if one exists |
| `PICKED_UP` | Not allowed in the basic implementation |
| `DELIVERED` | Not allowed |

## Idempotent order creation: handle the concurrent insert race

The common `SELECT first, then INSERT` implementation is not safe when two identical requests arrive at the same time.

Do not rely on catching `DataIntegrityViolationException` and querying again inside the same PostgreSQL transaction. A constraint violation can leave that transaction aborted.

Use PostgreSQL `INSERT ... ON CONFLICT DO NOTHING RETURNING`.

Recommended flow:

1. Authenticate the customer.
2. Validate the request and calculate a canonical request hash.
3. Generate the candidate order UUID.
4. Begin a transaction.
5. Insert `(customer_id, idempotency_key, request_hash, order_id)` with `ON CONFLICT DO NOTHING RETURNING order_id`.
6. If a row is returned, create the order with that UUID in the same transaction and commit.
7. If no row is returned, read the existing idempotency record in a new SQL statement.
8. If the stored hash differs, return `409 CONFLICT`.
9. If the hash matches, return the original order response.

The unique index serializes competing inserts for the same customer/key. If you keep a foreign key from the idempotency record to the not-yet-created order, make it deferrable and initially deferred. Otherwise, use one transaction and enforce the relationship in application logic.

---

# 8. Payment webhook

The required webhook is:

```http
POST /api/payments/webhook
X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256>
```

Body:

```json
{
  "id": "evt_1001",
  "type": "payment.succeeded",
  "data": {
    "order_id": "ORD-101",
    "amount": 350.00
  }
}
```

Required deployment secret:

```env
WEBHOOK_SECRET=whsec_aiopen_r2_test
```

## Verification flow

1. Read the raw request body bytes.
2. Parse `t` and `v1` from `X-Signature`.
3. Check the timestamp against a configured tolerance, such as five minutes.
4. Compute `HMAC-SHA256(secret, timestamp + "." + rawBody)`.
5. Compare decoded signature bytes with `MessageDigest.isEqual()`.
6. Parse the JSON only after signature verification.
7. Validate event type, order ID and exact amount.
8. Insert the provider event ID with `ON CONFLICT DO NOTHING`.
9. If the event already exists, return `200` without applying it again.
10. Lock and update the payment/order in one transaction.
11. Mark the webhook event processed and commit.

Do not parse and re-serialize JSON before signature verification. HMAC must use the exact raw bytes received.

Use `BigDecimal.compareTo()` or integer minor units for amount comparison. Do not compare payment amounts using `double`.

Only a verified `payment.succeeded` event can change payment status to `PAID`. The restaurant acceptance transition must reject an unpaid order.

---

# 9. Rider locations and dispatch

## 9.1 Location ingestion

Endpoint:

```http
POST /api/riders/{id}/location
```

Accept both request forms:

```json
{"lat": 28.4595, "lng": 77.0266}
```

```json
{"latitude": 28.4595, "longitude": 77.0266}
```

For every valid ping:

```text
GEOADD riders:geo <longitude> <latitude> <riderId>
HSET rider:loc:<riderId> latitude <lat> longitude <lng> updated_at <epochMillis>
SET rider:online:<riderId> 1 EX 60
```

Use Redis pipelining to reduce round trips. If the GEO, hash and TTL updates must be atomic as one operation, use a Lua script. A pipeline alone is not atomic.

Do not persist every five-second ping in PostgreSQL. Keep the latest location in Redis. Persist only business events or sampled history if required later.

Redis GEO members do not have an individual TTL. Keep online state in the separate TTL key. When a GEO query returns a rider whose online key has expired, skip that rider and optionally remove the stale GEO member. A periodic cleanup job can also remove stale members.

## 9.2 Nearby rider discovery

When an order becomes `READY`:

1. Read the restaurant's coordinates from PostgreSQL.
2. Run `GEOSEARCH` against `riders:geo` with distance ordering.
3. Check `rider:online:<id>` for every candidate.
4. Read rider capacity from PostgreSQL or a carefully maintained cache.
5. Exclude riders whose active order count is already at capacity.
6. Prefer eligible riders not previously offered this order.
7. If every eligible rider has already been tried, allow a new offer to a previously tried rider.
8. Persist an offer and a dispatch attempt.

Start with configurable radius expansion, for example `3 km -> 5 km -> 10 km`. Keep radius values in configuration.

Candidate discovery is only a selection hint. Capacity and assignment must be rechecked inside the acceptance transaction. Redis results can become stale between search and acceptance.

## 9.3 Evaluation hook must seed Redis

`POST /api/eval/actors` must not only create database records. It must also seed the Redis state needed for immediate dispatch.

For each generated actor:

- Create the actor row and corresponding role.
- Return an ID and JWT token.
- Create restaurants near the supplied `near.lat` and `near.lng`, with a small coordinate jitter.
- Create riders near the same location, with a small coordinate jitter.
- Set each rider's capacity from `rider_capacity`.
- Seed each rider into `riders:geo`.
- Seed `rider:loc:<id>` with coordinates and `updated_at`.
- Set `rider:online:<id>` with a 60-second TTL.

This lets automated tests create actors and dispatch an order immediately without first sending location pings. A later rider ping overwrites the seeded location.

Gate the endpoint behind `ENABLE_EVAL_HOOKS=true`. Enable that flag on the evaluator-facing deployment.

## 9.4 Asynchronous dispatch with a transactional outbox

The restaurant's `READY` API request should only:

1. Lock and validate the order.
2. Change status to `READY`.
3. Insert an `order_events` record.
4. Insert an `ORDER_READY` outbox event.
5. Commit and return.

The HTTP request must not perform Redis GEO search or wait for a rider response.

### Fast wake-up and reliable polling

Use both:

- An after-commit signal to wake the worker immediately.
- A scheduled poller every **250 ms** as a recovery/safety net.

Do not use the in-process wake-up signal as the durable queue. The outbox row is the durable record.

### Correct outbox claim and lease flow

Do not select pending rows, commit, and only then mark them claimed. The locks would be released before the claim is recorded.

Claim a batch by updating rows in one short transaction:

```sql
WITH jobs AS (
    SELECT id
    FROM outbox_events
    WHERE (status = 'PENDING' AND available_at <= NOW())
       OR (status = 'PROCESSING' AND lease_until <= NOW())
    ORDER BY created_at
    FOR UPDATE SKIP LOCKED
    LIMIT 20
)
UPDATE outbox_events AS o
SET status = 'PROCESSING',
    locked_at = NOW(),
    lease_until = NOW() + INTERVAL '30 seconds',
    attempts = attempts + 1
FROM jobs
WHERE o.id = jobs.id
RETURNING o.*;
```

Commit the claim transaction before doing the dispatch work. Process claimed jobs idempotently. On success, mark the outbox row `PROCESSED`. On transient failure, set it back to `PENDING` with a future `available_at` using exponential backoff. After the configured retry limit, move it to `DEAD` and log the failure.

Expired `PROCESSING` leases are eligible for recovery. The partial indexes in the database section support both pending and expired-lease scans.

The transaction that creates an offer and marks the outbox event processed should be atomic. A retried event must not create a second active offer.

## 9.5 Offer timeout and retry

Offer states:

```text
PENDING -> ACCEPTED
PENDING -> EXPIRED
PENDING -> CANCELLED
```

When an offer is created:

```text
expires_at = database_now + 30 seconds
status = PENDING
```

The timeout worker changes an offer only when:

```sql
status = 'PENDING' AND expires_at <= NOW()
```

After it expires, create or wake a dispatch job for the next candidate.

### Re-offer policy

- First preference: a free rider who has not yet received an offer for this order.
- If untried eligible riders exist, choose the nearest one.
- If all eligible riders have already been tried, allow the system to cycle back to an earlier rider.
- Record every attempt and increment the round/attempt count.
- Do not add a permanent unique `(order_id, rider_id)` constraint.
- Keep only one pending offer for an order using the partial unique index.

This avoids a permanent dispatch failure when the candidate set is small.

## 9.6 Atomic offer acceptance

Endpoint:

```http
POST /api/riders/{id}/offers/{offerId}/accept
```

Use a single database transaction.

**Global lock order: order row first, rider row second.** Every code path that locks both rows must use this order. Never write a cancellation or delivery path that locks rider first and order second.

Acceptance flow:

1. Load the offer metadata needed to find its order.
2. Lock the order row with `SELECT ... FOR UPDATE`.
3. Lock the rider row with `SELECT ... FOR UPDATE`.
4. Verify the authenticated principal is this rider.
5. Verify the offer belongs to this rider and this order.
6. Verify the order is `READY` and has no assigned rider.
7. Atomically update the offer only if it is still pending and `expires_at > NOW()`.
8. Verify the rider is still online and has capacity.
9. Set `orders.rider_id`.
10. Increment `riders.active_orders`.
11. Mark the offer `ACCEPTED` and close/cancel any other pending offers for the order.
12. Commit.

If the offer conditional update affects zero rows, return `409`. This covers the case where the deadline passed even if the timeout worker has not run yet.

Representative conditional update:

```sql
UPDATE rider_offers
SET status = 'ACCEPTED'
WHERE id = :offerId
  AND rider_id = :riderId
  AND order_id = :orderId
  AND status = 'PENDING'
  AND expires_at > NOW();
```

Require exactly one affected row before assigning the rider.

The order and rider row locks serialize conflicting accepts. The database capacity check is the final guard. Do not rely on Java `synchronized`; it only coordinates threads in one JVM.

## 9.7 Release rider capacity exactly once

This was missing from the previous plan and is required for the 300-order load test.

When an assigned order transitions to `DELIVERED`, decrement the rider's `active_orders` in the same transaction as the state transition.

When an assigned order is cancelled before pickup, decrement the rider's `active_orders` in the same transaction. Close pending offers as well.

Rules:

- Lock the order first, then the rider.
- Decrement only when the transition actually changes the order from a non-terminal state to `DELIVERED` or an eligible `CANCELLED` state.
- Do not decrement again if the request is retried after the order is already terminal.
- Keep the `active_orders >= 0` database constraint.
- Consider a reconciliation query that compares `active_orders` with the count of assigned, not-yet-delivered orders during testing.

The capacity counter is denormalized state. Update it transactionally and test it under concurrent delivery/cancellation requests.

---

# 10. Live tracking and ETA

Use Server-Sent Events (SSE).

Endpoint:

```http
GET /api/orders/{id}/track
```

The customer must own the order. The initial connection should send a current snapshot. Each subsequent rider location ping or order status change should publish an update.

Example event:

```text
event: tracking_update
data: {"order_id":"ORD-101","status":"PICKED_UP","rider_lat":28.4595,"rider_lng":77.0266,"eta_minutes":9,"location_age_seconds":4}
```

Implementation steps:

1. Verify the caller's order access.
2. Create an `SseEmitter`.
3. Send the initial snapshot from PostgreSQL and Redis.
4. Subscribe to rider location changes and order status events.
5. Publish status, coordinates, ETA and location freshness.
6. Send periodic heartbeat events if needed by the hosting proxy.
7. Remove emitters on completion, timeout or error.
8. On reconnect, send a fresh snapshot. Do not depend on the previous SSE connection being durable.

For one application instance, an in-process emitter registry is sufficient. Use Redis Pub/Sub to fan out updates if more than one application instance is deployed. Pub/Sub is not a durable event log, so reconnection must always retrieve a fresh snapshot.

Do not put long-lived JWTs in URL query parameters. Use a client that can set the authorization header or a secure cookie strategy.

## ETA calculation

The backend calculates ETA. Gemini does not calculate ETA.

Use Haversine distance as an initial distance estimate:

```text
eta_minutes = ceil((distance_km / average_speed_km_per_hour) * 60 + buffer_minutes)
```

- Before pickup: estimate rider-to-restaurant travel, then account for the configured handoff/preparation state.
- After pickup: estimate rider-to-customer travel.
- Use configurable city speed and buffer values.
- State clearly that the first version is a distance-based estimate, not a road-routing prediction.

---

# 11. AI support and delay classification

M7 must be a real LLM-backed feature. Gemini understands the question, selects the required Java tools, receives their results, reasons over them and writes the response. The backend remains the source of truth.

## 11.1 Architecture

```mermaid
flowchart TD
    U[Customer question] --> C[POST /api/support/ask]
    C --> V[JWT and order ownership check]
    V --> O[Support orchestrator]
    O --> G[Gemini]
    G --> T{Select tools}
    T --> D[Order details tool]
    T --> H[Order timeline tool]
    T --> L[Rider location tool]
    T --> E[Delay evidence tool]
    D --> PG[(PostgreSQL)]
    H --> PG
    E --> PG
    L --> R[(Redis + ETA service)]
    PG --> G
    R --> G
    G --> A[AI-generated explanation]
    A --> RESP[Response with backend-verified facts]
```

## 11.2 Four read-only tools

| Tool | Data source | Purpose |
|---|---|---|
| `getOrderDetails` | PostgreSQL | Current order, payment and rider assignment |
| `getOrderTimeline` | PostgreSQL | Actual status transitions and timestamps |
| `getRiderLocation` | Redis + ETA service | Latest coordinates, online state and ETA |
| `getDelayEvidence` | PostgreSQL + delay service | Actual SLA durations, dispatch attempts and delay evidence |

Bind each tool instance to the authenticated customer's already-authorized order. Do not let Gemini pass an arbitrary `order_id` or `customer_id` to a tool. The controller must verify ownership before the tool object is created.

The tools are read-only. Gemini cannot modify an order, accept an offer, cancel an order or make a payment.

## 11.3 AI tool-calling flow

Customer request:

```json
{
  "order_id": "ORD-101",
  "question": "Where is my order and why is it late?"
}
```

Flow:

1. Controller authenticates the customer.
2. Order service verifies that the customer owns `ORD-101`.
3. Support factory creates tools scoped to that order.
4. Gemini interprets the question and chooses tools.
5. Spring AI executes the Java tool methods.
6. Tool results are returned to Gemini.
7. Gemini generates a natural-language explanation.
8. Backend attaches authoritative structured facts from the services.

Example response shape:

```json
{
  "answer": "Your order has been picked up. The restaurant took 18 minutes to prepare it against a 10-minute target. The current estimated delivery time is 9 minutes.",
  "verified_facts": {
    "status": "PICKED_UP",
    "delay_reason": "RESTAURANT_PREP_DELAY",
    "eta_minutes": 9,
    "location_available": true
  }
}
```

`verified_facts` must be created by the backend, not copied from the model response. The model must not be treated as an authoritative source of status, coordinates, payment state or ETA. For strict output validation, require the model to refer only to evidence IDs or fact keys supplied by tools, then render the critical status and ETA fields from backend values.

## 11.4 Delay reason classification

Create:

```java
public enum DelayReason {
    PAYMENT_PENDING,
    RESTAURANT_PREP_DELAY,
    NO_RIDER_AVAILABLE,
    RIDER_TRANSIT_DELAY,
    ON_TIME,
    UNKNOWN
}
```

Collect evidence from real events:

- Payment status and payment timestamps.
- Restaurant accepted and ready timestamps.
- Time spent waiting for a rider.
- Dispatch attempts and offer expiries.
- Rider pickup timestamp.
- Delivery ETA and actual delivery timestamp.

Use two stages:

**Stage 1: Deterministic evidence calculation**

Calculate SLA durations and identify clear conditions in Java. This creates the verified evidence set. It also provides a fallback if Gemini is unavailable.

**Stage 2: AI-assisted classification and explanation**

Send the structured evidence to Gemini and request a JSON object containing:

```json
{
  "reason": "RESTAURANT_PREP_DELAY",
  "explanation": "Preparation exceeded the configured target.",
  "evidence_event_ids": ["EVT-12", "EVT-19"]
}
```

Validate that:

- `reason` belongs to the allowed enum.
- Every returned evidence ID exists in the supplied evidence set.
- The selected reason is consistent with the order state and available measurements.
- Insufficient evidence produces `UNKNOWN`.

Persist the validated result in `order_delay_assessments`. The deterministic classifier is the fallback and test oracle. The AI adds interpretation; it does not invent source data.

The delay classifier is mandatory for M7. A full admin AI chat interface and advanced analytics dashboard are optional and must wait until all required APIs pass.

## 11.5 Support endpoint

```http
POST /api/support/ask
```

Initial system instructions:

```text
You are Tomato's delivery support assistant.

Use the provided tools to retrieve order facts.
Never invent order status, payment state, rider coordinates or ETA.
Use the order timeline and delay evidence to explain delays.
Do not disclose another customer's information.
Do not modify orders or payments.
If data is stale or unavailable, state that clearly.
If the tools do not provide enough evidence, say that the cause cannot be confirmed.
Use short, clear language.
```

Add:

- Maximum question length.
- Tool-call iteration limit.
- Model timeout.
- Request rate limit.
- Logging of tool names and execution outcomes.
- Safe fallback response when Gemini is unavailable.

## 11.6 Spring AI timebox and fallback

Give Spring AI integration **one hour** on Day 4.

Preferred path:

- Use Spring AI 2.1.1.
- Use `spring-ai-starter-model-google-genai`.
- Configure Gemini API key and model through environment variables.
- Use `ChatClient` and application-defined tool methods.

If the starter or auto-configuration blocks progress after one hour, use Spring's `RestClient` to call the Gemini API directly. Define the allowed function schemas in the request, parse only the known function names, execute the corresponding Java methods, send the tool results back to Gemini and cap the loop. This remains genuine AI tool calling. Do not replace it with a plain prompt-only call.

Do not add RAG, a vector database, MCP server or multiple agents. The data is structured transactional data. Four scoped tools are enough.

---

# 12. Local development setup

## 12.1 Install tools

- JDK 21.
- Git.
- Docker Engine and Docker Compose plugin.
- IntelliJ IDEA or VS Code.
- Maven Wrapper (committed with the project).
- PostgreSQL client and `redis-cli` for debugging.
- Python 3 for the simulator.
- Bruno or Postman for API calls.
- Google AI Studio API key for Gemini.

## 12.2 Generate the project

Open [Spring Initializr](https://start.spring.io/).

Choose:

```text
Project: Maven
Language: Java
Spring Boot: 4.2.1
Packaging: Jar
Java: 21
```

Add these capabilities/dependencies. Use the exact Boot 4 starter artifact names:

```text
spring-boot-starter-webmvc
spring-boot-starter-security
spring-boot-starter-data-jpa
spring-boot-starter-data-redis
spring-boot-starter-validation
spring-boot-starter-flyway
spring-ai-starter-model-google-genai
PostgreSQL JDBC driver
Flyway PostgreSQL database module
JJWT API + implementation + Gson integration (avoid coupling JJWT to the Boot 4 Jackson 3 mapper)
springdoc-openapi-starter-webmvc-ui 3.2.1
JUnit / Mockito / Spring test support
Testcontainers PostgreSQL and Redis modules
```

Use Spring Boot dependency management for Spring dependencies. Use the Spring AI 2.1.1 BOM for Spring AI modules. Do not manually override versions managed by those BOMs unless required.

For Boot 4, use the Boot 4 modular web starter `spring-boot-starter-webmvc` and Flyway starter `spring-boot-starter-flyway`. Add the PostgreSQL Flyway database support module as required by the Flyway release. For OpenAPI, use springdoc 3.x; springdoc 2.x targets Spring Boot 3.

## 12.3 Docker Compose

Create `docker-compose.yml`:

```yaml
services:
  postgres:
    image: postgres:17-alpine
    container_name: tomato-postgres
    environment:
      POSTGRES_DB: tomato
      POSTGRES_USER: tomato
      POSTGRES_PASSWORD: tomato_dev
    ports:
      - "5432:5432"
    volumes:
      - postgres_data:/var/lib/postgresql/data
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U tomato -d tomato"]
      interval: 5s
      timeout: 3s
      retries: 10

  redis:
    image: redis:8-alpine
    container_name: tomato-redis
    ports:
      - "6379:6379"
    volumes:
      - redis_data:/data
    healthcheck:
      test: ["CMD", "redis-cli", "ping"]
      interval: 5s
      timeout: 3s
      retries: 10

volumes:
  postgres_data:
  redis_data:
```

Start services:

```bash
docker compose up -d
docker compose ps
```

Check PostgreSQL:

```bash
docker exec -it tomato-postgres psql -U tomato -d tomato
```

Check Redis:

```bash
docker exec -it tomato-redis redis-cli ping
```

Expected Redis output:

```text
PONG
```

## 12.4 Environment variables

Create `.env.example`:

```env
DATABASE_URL=jdbc:postgresql://localhost:5432/tomato
DATABASE_USERNAME=tomato
DATABASE_PASSWORD=tomato_dev

REDIS_HOST=localhost
REDIS_PORT=6379

JWT_SECRET=replace_with_a_random_secret_at_least_32_bytes
JWT_TTL_MINUTES=60

GEMINI_API_KEY=replace_me
GEMINI_MODEL=choose_a_current_tool_calling_model

WEBHOOK_SECRET=whsec_aiopen_r2_test
ENABLE_EVAL_HOOKS=true

DISPATCH_POLL_MS=250
DISPATCH_OFFER_TIMEOUT_SECONDS=30
RIDER_LOCATION_TTL_SECONDS=60
```

Do not commit the real `.env`. On the deployment platform, configure each value through its environment-variable settings.

## 12.5 Application configuration

Use environment-variable placeholders in `application.yml`. Confirm property names against the selected Spring AI 2.1.1 documentation.

```yaml
spring:
  application:
    name: tomato-live

  datasource:
    url: ${DATABASE_URL}
    username: ${DATABASE_USERNAME}
    password: ${DATABASE_PASSWORD}

  jpa:
    hibernate:
      ddl-auto: validate
    open-in-view: false

  flyway:
    enabled: true

  data:
    redis:
      host: ${REDIS_HOST:localhost}
      port: ${REDIS_PORT:6379}

  ai:
    google:
      genai:
        api-key: ${GEMINI_API_KEY}
        chat:
          model: ${GEMINI_MODEL}

springdoc:
  swagger-ui:
    path: /docs

app:
  eval:
    enabled: ${ENABLE_EVAL_HOOKS:false}
  dispatch:
    poll-ms: ${DISPATCH_POLL_MS:250}
    offer-timeout-seconds: ${DISPATCH_OFFER_TIMEOUT_SECONDS:30}
  rider:
    location-ttl-seconds: ${RIDER_LOCATION_TTL_SECONDS:60}
  payment:
    webhook-secret: ${WEBHOOK_SECRET}
  jwt:
    secret: ${JWT_SECRET}
    ttl-minutes: ${JWT_TTL_MINUTES:60}
```

Set `ddl-auto: validate`; use Flyway for schema changes. Do not use Hibernate `create` or `update` for the submitted application.

---

# 13. Testing strategy

Test the database and Redis behaviour. Mockito-only tests cannot prove row locking, unique indexes or Redis GEO behaviour.

## Unit tests

- State machine legal and illegal transitions.
- Delay rule calculations.
- ETA calculation.
- HMAC calculation and signature parser.
- Request hash canonicalization.
- JWT role extraction.

## Integration tests with Testcontainers

- PostgreSQL migrations.
- Concurrent idempotency-key inserts.
- Duplicate webhook event insert.
- Pessimistic order/rider locks.
- Atomic offer acceptance.
- Rider capacity increment/decrement.
- Outbox claim with multiple workers.
- Lease recovery after simulated worker crash.
- Redis GEO search.
- Redis online TTL expiry.
- SSE initial snapshot and event delivery.

## Required scenario tests

| Scenario | Expected result |
|---|---|
| Same idempotency key and same request twice | Same order returned |
| Same key with different request body | `409 CONFLICT` |
| Two identical order requests at the same time | One order only |
| Unpaid order accepted by restaurant | Rejected |
| Illegal status transition | `409 CONFLICT` |
| Forged webhook | Rejected |
| Valid webhook replay | `200`, no duplicate payment processing |
| Location ping | Redis GEO/hash updated; TTL refreshed |
| Rider silent for 60 seconds | Candidate is treated as offline |
| Offer accepted after deadline | `409 CONFLICT` |
| Two riders accept one order | Exactly one succeeds |
| One rider accepts two orders concurrently with one slot left | At most one succeeds |
| Order delivered | Rider active count decremented exactly once |
| Assigned order cancelled before pickup | Rider active count decremented exactly once |
| Same rider receives a later re-offer | Allowed; new offer history row |
| Worker crashes after claiming outbox job | Lease expiry makes it recoverable |
| Customer requests another customer's order | `403` or `404` |
| AI receives stale rider location | Says current location is unavailable/stale |
| Gemini unavailable | Safe deterministic fallback |

## Concurrency acceptance criteria

Run 100 riders and 300 orders over 2 minutes. Record:

- Created orders.
- Orders reaching `READY`.
- Offers created.
- Offers accepted.
- Offer expiries.
- Successful assignments.
- Duplicate assignment count.
- Rider capacity violations.
- Outbox retry/dead-letter count.
- Dispatch latency percentiles.

Hard correctness targets:

```text
Double assignments: 0
Capacity violations: 0
Negative active_orders: 0
Expired offer acceptances: 0
Duplicate payment processing: 0
Lost READY dispatch events: 0
```

Do not report a pass if the simulator did not verify the database invariants.

## Dispatch simulator

Create `simulator/dispatch_simulator.py`.

It should:

1. Call `/api/eval/actors` to create riders, restaurants and customers.
2. Store the returned IDs and role tokens.
3. Send rider pings every five seconds.
4. Create orders with unique idempotency keys.
5. Generate correctly signed payment webhooks.
6. Move restaurant orders through `ACCEPTED` and `READY`.
7. Poll rider offers.
8. Accept selected offers concurrently.
9. Move assigned orders through pickup and delivery.
10. Query final order and rider state.
11. Report latency, errors, double assignments and capacity violations.

Allow a base URL argument so the same simulator can test local and deployed environments.

---

# 14. Five-day implementation plan

The order matters. Do not start Gemini before order, payment, dispatch and tracking data are available.

## Day 1 — Foundation, actors, auth and eval contract

**Goal:** A running Boot application with PostgreSQL, Redis, Flyway, JWT, `/docs` and the exact evaluation actor hook.

### 1.1 Project setup

- [ ] Create a public GitHub repository named `tomato-live` after the brief permits it.
- [ ] Generate Spring Boot 4.2.1 + Java 21 Maven project.
- [ ] Add `.gitignore` and `.env.example`.
- [ ] Add Docker Compose for PostgreSQL and Redis.
- [ ] Start both containers and verify health.
- [ ] Commit the Maven Wrapper.

### 1.2 Database foundation

- [ ] Create Flyway V1 for `users` and actor profile tables.
- [ ] Create V2 for orders, payments and order events.
- [ ] Create V3 for idempotency keys and webhook events.
- [ ] Create V4 for offers, dispatch attempts and outbox events.
- [ ] Add the unique indexes and checks listed in this blueprint.
- [ ] Confirm Hibernate validates the schema successfully.

### 1.3 Actor and authentication package

- [ ] Implement `User`, `Customer`, `Restaurant` and `Rider` entities.
- [ ] Add role enum and repository methods.
- [ ] Implement password hashing.
- [ ] Implement JWT issuance and validation.
- [ ] Add one `OncePerRequestFilter`.
- [ ] Configure role authorization and resource ownership helpers.
- [ ] Add a consistent error response.

### 1.4 Evaluation actors

- [ ] Implement `POST /api/eval/actors` with the exact request shape.
- [ ] Accept `near.lat` and `near.lng`.
- [ ] Accept `rider_capacity`.
- [ ] Return `riders`, `restaurants` and `customers` arrays with exact fields.
- [ ] Generate role-correct JWTs.
- [ ] Seed restaurant coordinates near the requested location with small jitter.
- [ ] Seed riders into Redis GEO.
- [ ] Seed each rider's latest location hash.
- [ ] Set each rider's online key to a 60-second TTL.
- [ ] Gate the endpoint with `ENABLE_EVAL_HOOKS`.

### 1.5 API docs and smoke tests

- [ ] Configure springdoc 3.2.1.
- [ ] Set Swagger UI path to `/docs`.
- [ ] Add bearer-token security scheme.
- [ ] Verify PostgreSQL, Redis, migrations, JWT and eval hook.

**Day 1 exit criteria:** App starts, migrations pass, actors are created, returned tokens authenticate, test riders are already visible in Redis GEO, and `/docs` opens.

## Day 2 — Orders, state machine, payments and idempotency

**Goal:** Complete the order and payment lifecycle and persist dispatch intent.

### 2.1 Order APIs

- [ ] Implement `POST /api/orders`.
- [ ] Require `Idempotency-Key`.
- [ ] Validate customer and restaurant.
- [ ] Calculate totals on the server.
- [ ] Implement `GET /api/orders/{id}`.
- [ ] Ensure JSON always contains `id`, `status` and `total`.
- [ ] Implement `POST /api/orders/{id}/status`.

### 2.2 Concurrent idempotency

- [ ] Canonicalize and hash the request body.
- [ ] Generate an order UUID.
- [ ] Use `INSERT ... ON CONFLICT DO NOTHING RETURNING`.
- [ ] Return the original order for the same key and same hash.
- [ ] Return `409` for the same key with a different hash.
- [ ] Add a simultaneous duplicate-request integration test.

### 2.3 Order state machine

- [ ] Implement allowed transition validation.
- [ ] Enforce payment-before-acceptance.
- [ ] Enforce restaurant/rider role ownership.
- [ ] Record every transition in `order_events`.
- [ ] Implement the cancellation rules.

### 2.4 Payment webhook

- [ ] Capture raw body bytes.
- [ ] Parse `X-Signature`.
- [ ] Verify timestamp freshness.
- [ ] Compute HMAC-SHA256 over `t.rawBody`.
- [ ] Compare with `MessageDigest.isEqual()`.
- [ ] Validate event type, order and amount.
- [ ] Use unique event ID plus `ON CONFLICT DO NOTHING`.
- [ ] Update payment status in a transaction.
- [ ] Set deployment secret to `whsec_aiopen_r2_test`.

### 2.5 Outbox write path

- [ ] Create the outbox repository and entity.
- [ ] Insert `ORDER_READY` event in the same transaction as the READY state change.
- [ ] Add `PENDING`, `PROCESSING`, `PROCESSED` and `DEAD` states.
- [ ] Add retry, lease and error fields.
- [ ] Add the pending and lease indexes.

**Day 2 exit criteria:** Duplicate order creation is safe under concurrency, unpaid acceptance is rejected, webhook forgery/replay tests pass, and READY writes a durable outbox event.

## Day 3 — Redis location, async dispatch and concurrency

**Goal:** Complete the central dispatch requirement. This is the highest-priority engineering day.

### 3.1 Rider location ingestion

- [ ] Implement `POST /api/riders/{id}/location`.
- [ ] Accept `lat/lng`, `latitude/longitude` and `lon` aliases as specified.
- [ ] Validate coordinates are in range.
- [ ] Verify rider identity against JWT and path ID.
- [ ] Update GEO, location hash and online TTL.
- [ ] Add offline filtering and stale GEO cleanup.

### 3.2 Rider discovery

- [ ] Implement radius-based `GEOSEARCH`.
- [ ] Sort candidates by distance.
- [ ] Verify online TTL keys.
- [ ] Filter full riders using current capacity data.
- [ ] Prefer previously untried riders.
- [ ] Re-offer to previously tried riders only when no untried eligible rider exists.

### 3.3 Outbox worker

- [ ] Implement batch claim using `FOR UPDATE SKIP LOCKED` and atomic `UPDATE ... RETURNING`.
- [ ] Poll every 250 ms.
- [ ] Add after-commit wake-up signal.
- [ ] Claim with a 30-second lease.
- [ ] Recover expired PROCESSING leases.
- [ ] Add exponential retry and DEAD state.
- [ ] Make dispatch handling idempotent.

### 3.4 Offer lifecycle

- [ ] Create a single PENDING offer per order.
- [ ] Set expiry to 30 seconds.
- [ ] Implement atomic PENDING-to-EXPIRED update.
- [ ] Enqueue next dispatch attempt after expiry.
- [ ] Add re-offer support without `UNIQUE(order_id, rider_id)`.
- [ ] Implement `GET /api/riders/{id}/offers` with exact snake_case keys.

### 3.5 Atomic acceptance and capacity release

- [ ] Implement rider offer acceptance.
- [ ] Lock order first, then rider.
- [ ] Use an expiry-aware conditional offer update.
- [ ] Verify rider online and capacity inside the transaction.
- [ ] Assign exactly one rider.
- [ ] Increment `active_orders` exactly once.
- [ ] Close other pending offers.
- [ ] Decrement `active_orders` on successful delivery.
- [ ] Decrement `active_orders` on eligible cancellation before pickup.
- [ ] Ensure retrying a terminal transition does not decrement again.

### 3.6 Real database concurrency tests

- [ ] Two riders accept one order at the same time.
- [ ] One rider accepts two offers with one remaining slot.
- [ ] Offer timeout races with acceptance.
- [ ] Delivery races with a retry.
- [ ] Multiple workers claim outbox events.
- [ ] Worker crashes and lease recovery works.

**Day 3 exit criteria:** No duplicate assignments, no capacity violations, no negative active count, no acceptance after expiry, and READY orders are dispatched asynchronously.

## Day 4 — SSE, ETA, Gemini support and delay classification

**Goal:** Complete customer tracking and M7.

### 4.1 Tracking and ETA

- [ ] Implement `TrackingService`.
- [ ] Implement Haversine distance and ETA.
- [ ] Use rider-to-restaurant distance before pickup.
- [ ] Use rider-to-customer distance after pickup.
- [ ] Publish rider location changes to active order channels.
- [ ] Publish order status changes.
- [ ] Implement SSE connection registry and cleanup.
- [ ] Send initial snapshot and reconnect snapshot.
- [ ] Add heartbeat events if required by hosting proxy.

### 4.2 SSE API

- [ ] Implement `GET /api/orders/{id}/track`.
- [ ] Verify customer ownership.
- [ ] Send status, rider coordinates, ETA and location age.
- [ ] Test with `curl -N` and a bearer token.

### 4.3 Gemini and Spring AI

- [ ] Create Gemini API key.
- [ ] Add Spring AI 2.1.1 Google GenAI starter.
- [ ] Configure API key and model through environment variables.
- [ ] Build a simple ChatClient request.
- [ ] Verify one function/tool call.
- [ ] Stop and switch to `RestClient` if setup exceeds one hour.

### 4.4 Support tools and orchestration

- [ ] Implement `getOrderDetails`.
- [ ] Implement `getOrderTimeline`.
- [ ] Implement `getRiderLocation`.
- [ ] Implement `getDelayEvidence`.
- [ ] Bind tools to the authenticated customer's authorized order.
- [ ] Make all customer tools read-only.
- [ ] Implement the model tool-call loop or Spring AI tool execution.
- [ ] Limit tool-call iterations and upstream timeout.
- [ ] Return AI answer plus backend-verified structured facts.
- [ ] Add fallback when Gemini is unavailable.

### 4.5 Delay classification

- [ ] Implement `DelayReason` enum including `UNKNOWN`.
- [ ] Calculate payment, preparation, dispatch and rider-transit evidence.
- [ ] Implement deterministic fallback classification.
- [ ] Ask Gemini to classify/explain structured evidence.
- [ ] Validate enum and evidence event IDs.
- [ ] Save assessment in `order_delay_assessments`.
- [ ] Return `UNKNOWN` when evidence is insufficient.

### 4.6 Support endpoint tests

- [ ] “Where is my order?”
- [ ] “Why is my order late?”
- [ ] No rider assigned.
- [ ] Stale location.
- [ ] Payment pending.
- [ ] Restaurant preparation delay.
- [ ] Cross-customer order access.
- [ ] Gemini timeout or invalid output.

**Day 4 exit criteria:** SSE works, ETA updates, Gemini genuinely calls application tools, verified facts are returned by the backend, and delay classification is evidence-backed.

## Day 5 — Integration, simulator, deployment and README

**Goal:** Verify the full lifecycle and submit a stable deployment.

### 5.1 Full lifecycle test

- [ ] Create order as customer.
- [ ] Sign and send successful payment webhook.
- [ ] Restaurant accepts order.
- [ ] Restaurant marks order READY.
- [ ] Outbox worker dispatches asynchronously.
- [ ] Rider receives offer and accepts.
- [ ] Customer opens SSE tracking.
- [ ] Rider sends location pings.
- [ ] Rider marks PICKED_UP.
- [ ] Rider marks DELIVERED.
- [ ] Verify `active_orders` returns to its previous value.
- [ ] Verify order event history and final JSON.

### 5.2 Load simulator

- [ ] Run 100 riders and 300 orders over 2 minutes.
- [ ] Send rider pings at five-second intervals.
- [ ] Accept offers concurrently.
- [ ] Complete enough deliveries to exercise capacity release.
- [ ] Record dispatch latency and error counts.
- [ ] Assert zero double assignment and capacity violation.

### 5.3 AI verification

- [ ] Confirm tools are selected by Gemini, not hardcoded by question text.
- [ ] Confirm tool execution uses actual PostgreSQL/Redis services.
- [ ] Confirm another customer's order is blocked before tool creation.
- [ ] Confirm stale locations are not presented as current.
- [ ] Confirm verified status/ETA fields come from backend code.
- [ ] Confirm fallback output is honest when Gemini is unavailable.

### 5.4 Container and deployment

- [ ] Create a multi-stage Dockerfile.
- [ ] Configure production environment variables.
- [ ] Deploy the application container.
- [ ] Provision managed PostgreSQL and Redis.
- [ ] Configure `WEBHOOK_SECRET=whsec_aiopen_r2_test`.
- [ ] Configure `ENABLE_EVAL_HOOKS=true` on the evaluator-facing deployment.
- [ ] Confirm SSE works through the hosting proxy.
- [ ] Confirm migrations run on deployment.

### 5.5 Final API contract check

- [ ] Exact endpoint paths and HTTP methods.
- [ ] `Idempotency-Key` accepted on order creation.
- [ ] Location accepts aliases.
- [ ] Offer response has `offer_id` and `order_id`.
- [ ] Eval response contains exact actor arrays and fields.
- [ ] Webhook signature matches raw body.
- [ ] Order JSON contains `id`, `status`, `total`.
- [ ] `/docs` opens.
- [ ] SSE emits updates.
- [ ] AI support is reachable.

### 5.6 README and submission

Include:

1. Project overview and feature list.
2. Architecture diagram.
3. Technology versions.
4. Local setup and environment variables.
5. Database design.
6. API contracts and examples.
7. Order state machine.
8. Dispatch and outbox algorithm.
9. Lock ordering and race prevention.
10. Offer expiry and re-offer policy.
11. Rider capacity increment/decrement rules.
12. Payment webhook verification.
13. Redis location design.
14. SSE and ETA behaviour.
15. AI tools and grounding approach.
16. Delay classification categories.
17. Test and simulator commands.
18. Deployment URL and Swagger URL.

**Day 5 exit criteria:** Public repository, deployed API, working docs, full lifecycle test, stress test report and no known critical concurrency failure.

---

# 15. Evaluation priorities and scope control

The brief assigns 100 mandatory points and up to 30 bonus points.

| Evaluation area | Points | Priority |
|---|---:|---|
| API design and auth | 10 | High |
| State machine and idempotency | 15 | Very high |
| Location store | 10 | High |
| Dispatch concurrency | 20 | Critical |
| Live tracking and ETA | 15 | Very high |
| Payment webhook | 10 | Very high |
| AI support | 10 | High |
| Engineering, tests and deployment | 10 | Very high |
| Bonus features | +30 | Only after all mandatory checks pass |

## Build in this order

1. Exact contract and authentication.
2. Order state machine and idempotency.
3. Payment webhook.
4. Redis location storage.
5. Asynchronous outbox and dispatch.
6. Concurrency correctness and capacity release.
7. SSE and ETA.
8. AI tool calling and delay classification.
9. Stress test and deployment.

## Do not build yet

- Kafka.
- Microservices.
- RAG or vector database.
- MCP server.
- Multiple AI agents.
- Admin AI chatbot.
- Two-order route batching.
- Surge pricing.
- Frontend dashboard.

After all 100 mandatory points and live deployment are verified, add one small bonus such as Redis rate limiting. Consider batching only after single-order dispatch is stable.

---

# 16. Final project definition for GitHub

## Tomato Live
### Real-Time Food Delivery, Intelligent Dispatch and AI-Powered Tracking Backend

Tomato Live is a Java-based food delivery backend built with Spring Boot. It provides idempotent order creation, signed payment webhook processing, asynchronous rider dispatch, Redis-based geographical discovery, real-time GPS tracking and Gemini-powered customer support.

PostgreSQL stores authoritative business state. Redis handles rider location updates, online status and real-time event distribution. A transactional outbox decouples order state changes from dispatch work. PostgreSQL row locks and conditional updates protect order assignment and rider capacity under concurrent requests.

### Core capabilities

**Order management**
- JWT authentication and role-based access.
- Strict order state machine.
- Concurrent-safe idempotency keys.
- Transactional order event history.

**Dispatch**
- Durable PostgreSQL transactional outbox.
- Fast after-commit wake-up with 250 ms polling fallback.
- Redis GEO nearest-rider discovery.
- 30-second rider offers and automatic reassignment.
- Re-offer support after all candidates have been tried.
- Database-level concurrency protection.
- Rider capacity release on delivery and eligible cancellation.

**Tracking**
- Five-second rider location ingestion.
- Redis GEO index and 60-second online TTL.
- SSE live tracking.
- Distance-based ETA updates.

**Payments**
- Raw-body HMAC-SHA256 webhook verification.
- Timestamp freshness checks.
- Event-ID replay protection.
- Idempotent payment state changes.

**AI support**
- Gemini conversational customer support.
- Spring AI function/tool calling.
- Read-only tools for order, timeline, rider location and delay evidence.
- Verified structured status and ETA facts.
- Evidence-backed delay classification.
- Honest fallback when information or the AI provider is unavailable.

### Technology stack

- Java 21
- Spring Boot 4.2.1
- Spring AI 2.1.1
- PostgreSQL 17
- Redis 8
- Spring Security and JWT
- Spring Data JPA / Hibernate
- Spring Data Redis
- Server-Sent Events
- Flyway
- OpenAPI / Swagger UI
- Docker and Docker Compose
- JUnit 5, Mockito and Testcontainers

### Engineering focus

The implementation emphasizes transactional consistency, idempotency, durable asynchronous processing, database-level concurrency control, efficient geographical queries, stale-location handling and grounded AI tool calling.

---

# 17. Start now: first implementation checklist

Do these tasks in order. Do not start all packages at once.

1. Create the public repository `tomato-live` when the brief permits it.
2. Generate a Spring Boot 4.2.1 / Java 21 Maven project.
3. Add the compatible Spring AI 2.1.1 and springdoc 3.2.1 dependencies.
4. Add Docker Compose for PostgreSQL and Redis.
5. Start and health-check both containers.
6. Configure Flyway and create the first actor migration.
7. Implement the actor entities and JWT filter.
8. Implement `/api/eval/actors` with Redis GEO and TTL seeding.
9. Configure `/docs`.
10. Commit the working foundation before building order logic.

## Official documentation

- [Spring Boot 4.2 Reference](https://docs.spring.io/spring-boot/reference/)
- [Spring AI 2.1 Reference](https://docs.spring.io/spring-ai/reference/)
- [Spring AI Google GenAI integration](https://docs.spring.io/spring-ai/reference/integrations/models/google-genai/)
- [Spring AI tool calling](https://docs.spring.io/spring-ai/reference/api/tools.html)
- [PostgreSQL documentation](https://www.postgresql.org/docs/current/)
- [Redis documentation](https://redis.io/docs/latest/)
- [springdoc-openapi](https://springdoc.org/)
- [Testcontainers](https://testcontainers.com/)

## Final engineering rules

1. The database enforces critical invariants. Java validates business rules. The AI explains verified data.
2. Always lock the order before the rider when an operation needs both rows.
3. Treat offer expiry as a database condition, not as a timer-only rule.
4. Treat the outbox as durable state. A scheduler or in-process signal is only a delivery mechanism.
5. Release rider capacity on delivery and eligible cancellation, exactly once.
6. Keep the exact evaluator contract separate from internal Java naming.
7. Do not spend time on optional features until the mandatory lifecycle and deployed contract pass.

**The target is one complete delivery lifecycle that works from order creation through payment, dispatch, rider acceptance, live tracking and delivery. The AI must explain verified order data, while the database prevents assignment and capacity races.**
