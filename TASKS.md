# TASKS.md — five-day implementation tracker

## Agent execution rule

At the start of each coding session:

1. Read `AGENTS.md` and `CONTRACT.md`.
2. Find the first unchecked task below.
3. Implement only that task and its directly required tests.
4. Run `./mvnw test`.
5. Fix failures. Do not mark a task complete while tests fail.
6. Mark `[x]` only after the task works and tests pass.
7. Do not skip ahead or add bonus features before mandatory requirements work.

If a task is blocked by a missing prerequisite, report the blocker and work only on the smallest prerequisite needed.

---

## Day 1 — Foundation, actors, authentication and evaluator hook

### 1. Repository and runtime
- [x] Create public GitHub repository after the brief unlocks.
- [x] Add Java 21 Maven Wrapper and verify `./mvnw -version`.
- [x] Add `.gitignore` for Java, IDE, logs, secrets, and build output.
- [x] Create `docker-compose.yml` with PostgreSQL and Redis health checks.
- [x] Add `.env.example` with variable names only; no real secrets.
- [x] Verify PostgreSQL and Redis start locally.

### 2. Spring Boot application
- [x] Create the Spring Boot 4.2.1 application.
- [x] Create the eight required top-level packages from `AGENTS.md`.
- [x] Add dependencies: WebMVC, Validation, Security, Data JPA, Redis, Actuator, Flyway, PostgreSQL driver, springdoc 3.2.1, JJWT including `jjwt-gson`, and test dependencies.
- [x] Add Spring AI 2.1.1 dependency behind the Day 4 integration task; do not configure Gemini yet.
- [x] Configure application profiles and environment-based properties.
- [x] Configure `/docs` Swagger UI path.
- [x] Add a health endpoint and verify application startup.

### 3. Database and common infrastructure
- [x] Add Flyway migration for users/actors and roles.
- [x] Add Flyway migration for restaurants and riders.
- [x] Add Flyway migration for orders, order events, payments, offers, webhook events, idempotency keys, and outbox events.
- [x] Add required foreign keys, check constraints, and indexes.
- [x] Add partial unique index for one `PENDING` offer per order/rider pair.
- [x] Confirm there is no `UNIQUE(order_id, rider_id)` constraint.
- [x] Set Hibernate schema mode to `validate` or `none`; never use `ddl-auto=update`.
- [x] Add global exception handling and the consistent error response.
- [x] Add request validation and validation-error mapping.

### 4. Authentication and actors
- [x] Implement password hashing and user lookup.
- [x] Implement JWT creation with subject and role claims.
- [x] Implement one `OncePerRequestFilter` for JWT authentication.
- [x] Configure role-based route authorization.
- [x] Add actor creation/service logic for customer, restaurant, rider, and admin.
- [x] Add tests for missing, invalid, expired, and valid JWTs.
- [x] Add tests for role and ownership restrictions.

### 5. Evaluation hook
- [x] Implement `POST /api/eval/actors` behind `ENABLE_EVAL_HOOKS`.
- [x] Match the exact request and response contract in `CONTRACT.md`.
- [x] Accept `lat`/`latitude` and `lng`/`lon`/`longitude` in the `near` DTO.
- [x] Create requested actors in PostgreSQL.
- [x] Generate signed JWTs for each returned actor.
- [x] Seed rider GEO members, latest-location hashes, and 60-second online TTL keys in Redis.
- [x] Create restaurants near the supplied coordinate with coordinate jitter.
- [x] Test that dispatch discovery can find seeded riders before any explicit location ping.
- [x] Verify `/docs` exposes the implemented endpoints.

**Day 1 exit gate:** application starts; migrations pass; JWT works; eval hook returns exact JSON; Redis contains seeded riders; `/docs` opens.

---

## Day 2 — Order lifecycle, idempotency and payment webhook

### 1. Order creation and retrieval
- [x] Implement order request/response DTOs and validation.
- [x] Implement `POST /api/orders` for authenticated customers.
- [x] Calculate totals server-side from validated menu/item data.
- [x] Implement atomic idempotency claim with `INSERT ... ON CONFLICT DO NOTHING`.
- [x] Compare canonical request hashes for reused keys.
- [x] Return the original order for same-key/same-payload retries.
- [x] Return `409` for same-key/different-payload requests.
- [x] Implement `GET /api/orders/{id}` with ownership/role checks.
- [x] Ensure order JSON always contains `id`, `status`, and `total`.
- [x] Add concurrent duplicate-order integration test.

### 2. State machine and order events
- [x] Implement explicit legal transition rules.
- [x] Enforce `PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED`.
- [x] Implement documented cancellation rules.
- [x] Require `PAID` before `PLACED -> ACCEPTED`.
- [x] Persist order status changes and order events in one transaction.
- [x] Reject illegal transitions with `409`.
- [x] Add tests for every legal and illegal transition.
- [x] Ensure repeated status requests do not duplicate side effects.

### 3. Payment webhook
- [x] Implement webhook endpoint that receives raw request bytes.
- [x] Parse `X-Signature` timestamp and v1 signature.
- [x] Compute HMAC-SHA256 over `<timestamp>.<raw-body>`.
- [x] Compare signatures with a constant-time comparison.
- [x] Reject malformed signatures and stale timestamps.
- [x] Validate event type, order ID, and exact amount.
- [x] Insert webhook event ID under a unique constraint.
- [x] Process successful payment exactly once.
- [x] Make duplicate valid webhook deliveries return success without reprocessing.
- [x] Add tests for valid, forged, stale, malformed, duplicate, wrong-amount, and unknown-order events.

### 4. Transactional outbox foundation
- [x] Add outbox repository claim query using `FOR UPDATE SKIP LOCKED`.
- [x] Atomically update claimed rows to `PROCESSING` and return them.
- [x] Add lease expiry, attempts, `available_at`, and error metadata.
- [x] Add expired-lease recovery.
- [x] Add after-commit worker wake-up plus 200–300 ms polling safety net.
- [x] Add tests for two workers claiming disjoint batches.

**Day 2 exit gate:** order creation is idempotent under concurrency; state machine and payment webhook pass integration tests; outbox claim/recovery works.

---

## Day 3 — Rider location, dispatch and concurrency safety

### 1. Location ingestion
- [x] Implement `POST /api/riders/{id}/location`.
- [x] Enforce rider identity and coordinate bounds.
- [x] Accept all coordinate aliases from `CONTRACT.md`.
- [x] Write rider position to Redis GEO.
- [x] Write latest coordinates and timestamp to a Redis hash.
- [x] Refresh rider online key with 60-second TTL.
- [x] Publish location changes for active assigned orders.
- [x] Exclude expired online keys from candidate riders.
- [x] Add tests for location update, alias parsing, invalid coordinates, and offline expiry.

### 2. Rider discovery
- [x] Implement Redis GEO radius search.
- [x] Expand search radius using configured limits.
- [x] Filter offline riders and riders at capacity.
- [x] Prefer riders not previously offered this order.
- [x] Re-offer previously tried riders only when no untried eligible candidate remains.
- [x] Keep offer history; do not add permanent `(order_id, rider_id)` uniqueness.
- [x] Add partial unique index for simultaneous pending offers only.

### 3. Dispatch worker and offer lifecycle
- [x] Consume claimed outbox dispatch events.
- [x] Make dispatch event handling idempotent.
- [x] Create one pending offer with a 30-second expiry.
- [x] Implement timeout processing and next-rider selection.
- [x] Recover timed-out or abandoned dispatch work.
- [x] Implement `GET /api/riders/{id}/offers` with exact `offer_id` and `order_id` keys.
- [x] Add tests for no riders, offline riders, full riders, timeout, and retry.

### 4. Atomic offer acceptance
- [x] Implement `POST /api/riders/{id}/offers/{offerId}/accept`.
- [x] Lock order row first, then rider row. Never reverse this order.
- [x] Check offer ownership, pending status, and expiry inside the transaction.
- [x] Check order is READY and unassigned.
- [x] Check rider is online and below capacity.
- [x] Assign rider, accept offer, and increment `active_orders` atomically.
- [x] Reject late acceptance with `409`, even if timeout worker has not run.
- [x] Add database constraint/conditional update to prevent duplicate assignment.
- [x] Add race test where two riders accept the same order concurrently.
- [x] Add race test where one rider accepts offers for multiple orders at capacity.

### 5. Capacity release
- [x] Decrement `active_orders` once when an assigned order reaches `DELIVERED`.
- [x] Decrement `active_orders` once for an eligible cancellation after assignment.
- [x] Make release idempotent using a persisted assignment/capacity-release marker or equivalent guarded transition.
- [x] Lock order first, then rider when both locks are required.
- [x] Add tests for duplicate delivery/cancellation requests and concurrent release.

**Day 3 exit gate:** location ingestion and discovery work; dispatch is asynchronous; no double assignment; capacity never exceeds limit and is released exactly once.

---

## Day 4 — SSE tracking, ETA and Gemini support

### 1. Tracking and ETA
- [x] Implement customer-authorized `GET /api/orders/{id}/track`.
- [x] Return `text/event-stream`.
- [x] Send an initial tracking snapshot.
- [x] Publish order status events to tracking subscribers.
- [x] Publish rider location updates for assigned active orders.
- [x] Calculate ETA from current location and route phase using a documented estimate.
- [x] Mark stale/missing location and unknown ETA explicitly.
- [x] Handle SSE disconnects and emitter cleanup.
- [x] Add tests for authorization, initial snapshot, status update, location update, and stale location.

### 2. Gemini tool calling
- [x] Create and configure Gemini API key through environment variables.
- [x] Timebox Spring AI 2.1.1 integration to one hour.
- [x] Implement request-scoped/authorized tools for order details, timeline, rider location, and delay evidence.
- [x] Ensure tools enforce customer ownership before returning data.
- [x] Ensure model cannot execute arbitrary SQL, Redis commands, or order mutations.
- [x] Implement actual Gemini function/tool calling.
- [x] If Spring AI configuration blocks progress after one hour, use Spring `RestClient` with Gemini function declarations and a bounded tool-call loop.
- [x] Add timeouts, maximum tool-call count, and safe error handling.

### 3. Support API and grounded answers
- [x] Implement `POST /api/support/ask`.
- [x] Support “where is my order?” using order and rider-location tools.
- [x] Support “why is it late?” using order timeline and delay-evidence tools.
- [x] Require tool evidence before stating status, location, ETA, or delay cause.
- [x] Return a factual fallback when evidence is missing.
- [x] Return a safe fallback when Gemini is unavailable.
- [x] Add tests for unknown order, another customer's order, stale location, missing rider, and Gemini failure.

### 4. Delay classification
- [x] Define delay reason enum: `RESTAURANT_PREP_DELAY`, `NO_RIDER_AVAILABLE`, `RIDER_TRANSIT_DELAY`, `PAYMENT_PENDING`, `ON_TIME`, `UNKNOWN`.
- [x] Build deterministic evidence collection from order timestamps and events.
- [x] Use Gemini to classify only when useful evidence is available.
- [x] Validate model output against the enum.
- [x] Store classification with supporting event IDs/evidence.
- [x] Return `UNKNOWN` when evidence is insufficient.
- [x] Add tests for each classification and insufficient evidence.

**Day 4 exit gate:** SSE sends real updates; ETA is evidence-based; Gemini invokes real backend tools; support never invents facts; delay classification is validated.

---

## Day 5 — End-to-end tests, load simulation, deployment and submission

### 1. End-to-end lifecycle
- [x] Test customer creates order.
- [x] Test payment webhook marks payment paid.
- [x] Test restaurant accepts and prepares order.
- [x] Test READY event enters outbox.
- [x] Test dispatch creates rider offer.
- [x] Test rider accepts offer.
- [x] Test customer receives SSE updates.
- [x] Test pickup and delivery.
- [x] Verify rider capacity returns to its prior value.
- [x] Verify final order state and event history.

### 2. Dispatch simulator and stress tests
- [x] Create simulator for 100 riders and 300 orders over two minutes.
- [x] Generate rider location pings every five seconds.
- [x] Create orders and send valid payment webhooks.
- [x] Advance restaurant order states.
- [x] Poll rider offers and accept selected offers.
- [x] Record dispatch latency, throughput, timeouts, and failures.
- [x] Assert zero double assignments.
- [x] Assert zero capacity violations.
- [x] Assert zero expired-offer acceptances.
- [x] Assert no permanently stuck `PROCESSING` outbox jobs after lease recovery.
- [x] Save a reproducible test command and sample output in the README.

### 3. Contract and security verification
- [x] Run every required endpoint against local deployment.
- [x] Verify exact paths and required JSON keys.
- [x] Verify `id`, `status`, and `total` on order responses.
- [x] Verify `offer_id` and `order_id` on rider offer responses.
- [x] Verify eval actor response and Redis seeding.
- [x] Verify webhook raw-body signature and replay protection.
- [x] Verify customer/restaurant/rider/admin authorization boundaries.
- [x] Verify `/docs`.
- [x] Verify SSE content type and reconnect behaviour.
- [x] Run full `./mvnw test`.

### 4. Deployment
- [x] Build Docker image with a multi-stage Dockerfile.
- [ ] Select a host that supports PostgreSQL, Redis, environment variables, and long-lived SSE connections.
- [ ] Deploy application and managed PostgreSQL/Redis.
- [ ] Configure database and Redis environment variables.
- [ ] Configure JWT secret.
- [ ] Configure Gemini API key.
- [ ] Set `WEBHOOK_SECRET=whsec_aiopen_r2_test` for evaluator compatibility.
- [ ] Set `ENABLE_EVAL_HOOKS=true` on the evaluator deployment.
- [ ] Run Flyway migrations on deployment.
- [ ] Run smoke tests against the public URL.

### 5. README and final submission
- [x] Add project overview and architecture diagram.
- [x] Add local setup and Docker Compose commands.
- [x] Document environment variables.
- [x] Document auth and actor/eval setup.
- [x] Document all required API routes and example payloads.
- [x] Explain state machine and cancellation rules.
- [x] Explain idempotency implementation.
- [x] Explain outbox claiming, leases, retries, and recovery.
- [x] Explain fixed lock order and capacity accounting.
- [x] Explain Redis GEO and 60-second rider expiry.
- [x] Explain SSE event format and ETA assumptions.
- [x] Explain Gemini tools, grounding, and delay classification.
- [x] Add test and simulator commands.
- [ ] Add deployed API URL and `/docs` URL.
- [x] Confirm GitHub repository is public.
- [ ] Remove secrets, debug endpoints, and temporary test data.
- [ ] Run final `./mvnw test` and verify clean Git status.

**Day 5 exit gate:** mandatory endpoints pass; full test suite passes; simulator invariants hold; public deployment and docs work; repository is public.

---

## Deferred until all mandatory requirements pass
- [ ] Redis rate limiting.
- [ ] Surge-aware assignment.
- [ ] Two-order route batching.
- [ ] Admin conversational analytics.
- [ ] Frontend application.
