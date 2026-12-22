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
- [ ] Add actor creation/service logic for customer, restaurant, rider, and admin.
- [ ] Add tests for missing, invalid, expired, and valid JWTs.
- [ ] Add tests for role and ownership restrictions.

### 5. Evaluation hook
- [ ] Implement `POST /api/eval/actors` behind `ENABLE_EVAL_HOOKS`.
- [ ] Match the exact request and response contract in `CONTRACT.md`.
- [ ] Accept `lat`/`latitude` and `lng`/`lon`/`longitude` in the `near` DTO.
- [ ] Create requested actors in PostgreSQL.
- [ ] Generate signed JWTs for each returned actor.
- [ ] Seed rider GEO members, latest-location hashes, and 60-second online TTL keys in Redis.
- [ ] Create restaurants near the supplied coordinate with coordinate jitter.
- [ ] Test that dispatch discovery can find seeded riders before any explicit location ping.
- [ ] Verify `/docs` exposes the implemented endpoints.

**Day 1 exit gate:** application starts; migrations pass; JWT works; eval hook returns exact JSON; Redis contains seeded riders; `/docs` opens.

---

## Day 2 — Order lifecycle, idempotency and payment webhook

### 1. Order creation and retrieval
- [ ] Implement order request/response DTOs and validation.
- [ ] Implement `POST /api/orders` for authenticated customers.
- [ ] Calculate totals server-side from validated menu/item data.
- [ ] Implement atomic idempotency claim with `INSERT ... ON CONFLICT DO NOTHING`.
- [ ] Compare canonical request hashes for reused keys.
- [ ] Return the original order for same-key/same-payload retries.
- [ ] Return `409` for same-key/different-payload requests.
- [ ] Implement `GET /api/orders/{id}` with ownership/role checks.
- [ ] Ensure order JSON always contains `id`, `status`, and `total`.
- [ ] Add concurrent duplicate-order integration test.

### 2. State machine and order events
- [ ] Implement explicit legal transition rules.
- [ ] Enforce `PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED`.
- [ ] Implement documented cancellation rules.
- [ ] Require `PAID` before `PLACED -> ACCEPTED`.
- [ ] Persist order status changes and order events in one transaction.
- [ ] Reject illegal transitions with `409`.
- [ ] Add tests for every legal and illegal transition.
- [ ] Ensure repeated status requests do not duplicate side effects.

### 3. Payment webhook
- [ ] Implement webhook endpoint that receives raw request bytes.
- [ ] Parse `X-Signature` timestamp and v1 signature.
- [ ] Compute HMAC-SHA256 over `<timestamp>.<raw-body>`.
- [ ] Compare signatures with a constant-time comparison.
- [ ] Reject malformed signatures and stale timestamps.
- [ ] Validate event type, order ID, and exact amount.
- [ ] Insert webhook event ID under a unique constraint.
- [ ] Process successful payment exactly once.
- [ ] Make duplicate valid webhook deliveries return success without reprocessing.
- [ ] Add tests for valid, forged, stale, malformed, duplicate, wrong-amount, and unknown-order events.

### 4. Transactional outbox foundation
- [ ] Add outbox repository claim query using `FOR UPDATE SKIP LOCKED`.
- [ ] Atomically update claimed rows to `PROCESSING` and return them.
- [ ] Add lease expiry, attempts, `available_at`, and error metadata.
- [ ] Add expired-lease recovery.
- [ ] Add after-commit worker wake-up plus 200–300 ms polling safety net.
- [ ] Add tests for two workers claiming disjoint batches.

**Day 2 exit gate:** order creation is idempotent under concurrency; state machine and payment webhook pass integration tests; outbox claim/recovery works.

---

## Day 3 — Rider location, dispatch and concurrency safety

### 1. Location ingestion
- [ ] Implement `POST /api/riders/{id}/location`.
- [ ] Enforce rider identity and coordinate bounds.
- [ ] Accept all coordinate aliases from `CONTRACT.md`.
- [ ] Write rider position to Redis GEO.
- [ ] Write latest coordinates and timestamp to a Redis hash.
- [ ] Refresh rider online key with 60-second TTL.
- [ ] Publish location changes for active assigned orders.
- [ ] Exclude expired online keys from candidate riders.
- [ ] Add tests for location update, alias parsing, invalid coordinates, and offline expiry.

### 2. Rider discovery
- [ ] Implement Redis GEO radius search.
- [ ] Expand search radius using configured limits.
- [ ] Filter offline riders and riders at capacity.
- [ ] Prefer riders not previously offered this order.
- [ ] Re-offer previously tried riders only when no untried eligible candidate remains.
- [ ] Keep offer history; do not add permanent `(order_id, rider_id)` uniqueness.
- [ ] Add partial unique index for simultaneous pending offers only.

### 3. Dispatch worker and offer lifecycle
- [ ] Consume claimed outbox dispatch events.
- [ ] Make dispatch event handling idempotent.
- [ ] Create one pending offer with a 30-second expiry.
- [ ] Implement timeout processing and next-rider selection.
- [ ] Recover timed-out or abandoned dispatch work.
- [ ] Implement `GET /api/riders/{id}/offers` with exact `offer_id` and `order_id` keys.
- [ ] Add tests for no riders, offline riders, full riders, timeout, and retry.

### 4. Atomic offer acceptance
- [ ] Implement `POST /api/riders/{id}/offers/{offerId}/accept`.
- [ ] Lock order row first, then rider row. Never reverse this order.
- [ ] Check offer ownership, pending status, and expiry inside the transaction.
- [ ] Check order is READY and unassigned.
- [ ] Check rider is online and below capacity.
- [ ] Assign rider, accept offer, and increment `active_orders` atomically.
- [ ] Reject late acceptance with `409`, even if timeout worker has not run.
- [ ] Add database constraint/conditional update to prevent duplicate assignment.
- [ ] Add race test where two riders accept the same order concurrently.
- [ ] Add race test where one rider accepts offers for multiple orders at capacity.

### 5. Capacity release
- [ ] Decrement `active_orders` once when an assigned order reaches `DELIVERED`.
- [ ] Decrement `active_orders` once for an eligible cancellation after assignment.
- [ ] Make release idempotent using a persisted assignment/capacity-release marker or equivalent guarded transition.
- [ ] Lock order first, then rider when both locks are required.
- [ ] Add tests for duplicate delivery/cancellation requests and concurrent release.

**Day 3 exit gate:** location ingestion and discovery work; dispatch is asynchronous; no double assignment; capacity never exceeds limit and is released exactly once.

---

## Day 4 — SSE tracking, ETA and Gemini support

### 1. Tracking and ETA
- [ ] Implement customer-authorized `GET /api/orders/{id}/track`.
- [ ] Return `text/event-stream`.
- [ ] Send an initial tracking snapshot.
- [ ] Publish order status events to tracking subscribers.
- [ ] Publish rider location updates for assigned active orders.
- [ ] Calculate ETA from current location and route phase using a documented estimate.
- [ ] Mark stale/missing location and unknown ETA explicitly.
- [ ] Handle SSE disconnects and emitter cleanup.
- [ ] Add tests for authorization, initial snapshot, status update, location update, and stale location.

### 2. Gemini tool calling
- [ ] Create and configure Gemini API key through environment variables.
- [ ] Timebox Spring AI 2.1.1 integration to one hour.
- [ ] Implement request-scoped/authorized tools for order details, timeline, rider location, and delay evidence.
- [ ] Ensure tools enforce customer ownership before returning data.
- [ ] Ensure model cannot execute arbitrary SQL, Redis commands, or order mutations.
- [ ] Implement actual Gemini function/tool calling.
- [ ] If Spring AI configuration blocks progress after one hour, use Spring `RestClient` with Gemini function declarations and a bounded tool-call loop.
- [ ] Add timeouts, maximum tool-call count, and safe error handling.

### 3. Support API and grounded answers
- [ ] Implement `POST /api/support/ask`.
- [ ] Support “where is my order?” using order and rider-location tools.
- [ ] Support “why is it late?” using order timeline and delay-evidence tools.
- [ ] Require tool evidence before stating status, location, ETA, or delay cause.
- [ ] Return a factual fallback when evidence is missing.
- [ ] Return a safe fallback when Gemini is unavailable.
- [ ] Add tests for unknown order, another customer's order, stale location, missing rider, and Gemini failure.

### 4. Delay classification
- [ ] Define delay reason enum: `RESTAURANT_PREP_DELAY`, `NO_RIDER_AVAILABLE`, `RIDER_TRANSIT_DELAY`, `PAYMENT_PENDING`, `ON_TIME`, `UNKNOWN`.
- [ ] Build deterministic evidence collection from order timestamps and events.
- [ ] Use Gemini to classify only when useful evidence is available.
- [ ] Validate model output against the enum.
- [ ] Store classification with supporting event IDs/evidence.
- [ ] Return `UNKNOWN` when evidence is insufficient.
- [ ] Add tests for each classification and insufficient evidence.

**Day 4 exit gate:** SSE sends real updates; ETA is evidence-based; Gemini invokes real backend tools; support never invents facts; delay classification is validated.

---

## Day 5 — End-to-end tests, load simulation, deployment and submission

### 1. End-to-end lifecycle
- [ ] Test customer creates order.
- [ ] Test payment webhook marks payment paid.
- [ ] Test restaurant accepts and prepares order.
- [ ] Test READY event enters outbox.
- [ ] Test dispatch creates rider offer.
- [ ] Test rider accepts offer.
- [ ] Test customer receives SSE updates.
- [ ] Test pickup and delivery.
- [ ] Verify rider capacity returns to its prior value.
- [ ] Verify final order state and event history.

### 2. Dispatch simulator and stress tests
- [ ] Create simulator for 100 riders and 300 orders over two minutes.
- [ ] Generate rider location pings every five seconds.
- [ ] Create orders and send valid payment webhooks.
- [ ] Advance restaurant order states.
- [ ] Poll rider offers and accept selected offers.
- [ ] Record dispatch latency, throughput, timeouts, and failures.
- [ ] Assert zero double assignments.
- [ ] Assert zero capacity violations.
- [ ] Assert zero expired-offer acceptances.
- [ ] Assert no permanently stuck `PROCESSING` outbox jobs after lease recovery.
- [ ] Save a reproducible test command and sample output in the README.

### 3. Contract and security verification
- [ ] Run every required endpoint against local deployment.
- [ ] Verify exact paths and required JSON keys.
- [ ] Verify `id`, `status`, and `total` on order responses.
- [ ] Verify `offer_id` and `order_id` on rider offer responses.
- [ ] Verify eval actor response and Redis seeding.
- [ ] Verify webhook raw-body signature and replay protection.
- [ ] Verify customer/restaurant/rider/admin authorization boundaries.
- [ ] Verify `/docs`.
- [ ] Verify SSE content type and reconnect behaviour.
- [ ] Run full `./mvnw test`.

### 4. Deployment
- [ ] Build Docker image with a multi-stage Dockerfile.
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
- [ ] Add project overview and architecture diagram.
- [ ] Add local setup and Docker Compose commands.
- [ ] Document environment variables.
- [ ] Document auth and actor/eval setup.
- [ ] Document all required API routes and example payloads.
- [ ] Explain state machine and cancellation rules.
- [ ] Explain idempotency implementation.
- [ ] Explain outbox claiming, leases, retries, and recovery.
- [ ] Explain fixed lock order and capacity accounting.
- [ ] Explain Redis GEO and 60-second rider expiry.
- [ ] Explain SSE event format and ETA assumptions.
- [ ] Explain Gemini tools, grounding, and delay classification.
- [ ] Add test and simulator commands.
- [ ] Add deployed API URL and `/docs` URL.
- [ ] Confirm GitHub repository is public.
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
