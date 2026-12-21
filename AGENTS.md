# AGENTS.md — Tomato Live engineering rules

## Project
- Build Tomato Live: a real-time food-delivery backend.
- Deliver a modular monolith. Do not split it into microservices.
- The REST API is the primary deliverable. A frontend is optional.
- Read `CONTRACT.md` before changing any API DTO, route, response, or webhook.
- Read `docs/BLUEPRINT.md` only when you need deeper design details.
- Follow `TASKS.md` in order. Implement only the next unchecked task unless the user explicitly changes scope.

## Fixed technology stack
- Java 21.
- Spring Boot 4.2.1.
- Spring AI 2.1.1 for Gemini tool calling.
- `springdoc-openapi` 3.2.1; Swagger UI path must be `/docs`.
- Maven Wrapper. Build and test with `./mvnw test`.
- PostgreSQL is the source of truth for orders, payments, offers, actors, and outbox events.
- Redis is for GEO search, latest rider locations, online TTLs, and transient real-time distribution.
- Spring Security with one custom `OncePerRequestFilter` and JJWT. Use `jjwt-gson`; do not add a second JWT validation stack.
- SSE for customer order tracking.
- Docker and Docker Compose for local infrastructure.
- JUnit 5, Mockito, Spring Boot Test, and Testcontainers for tests.
- Gemini API key and webhook secret must come from environment variables.

## Required package layout: exactly these eight top-level packages
```text
com.tomato
├── auth/
├── actor/
├── order/
├── payment/
├── dispatch/
├── tracking/
├── support/
└── common/
```
- Keep customer, restaurant, rider, and admin actor code under `actor/`.
- Do not create separate customer, restaurant, or rider top-level packages.
- Do not create a notification module for this five-day build.
- Keep controllers, services, repositories, entities, and DTOs inside the relevant domain package.

## Non-negotiable correctness invariants
1. **Lock order:** whenever a transaction must lock both an order and a rider, lock the order first and the rider second. Keep this order across every code path.
2. **Idempotency:** claim `(customer_id, idempotency_key)` with PostgreSQL `INSERT ... ON CONFLICT DO NOTHING`. Do not implement check-then-insert.
3. **Idempotency transaction:** create the idempotency record and order in one transaction. If the insert returns no row, load the existing record and compare `request_hash`; same hash returns the original order, different hash returns `409 Conflict`.
4. **Outbox claim:** claim jobs atomically with `FOR UPDATE SKIP LOCKED` plus an `UPDATE ... RETURNING` state transition to `PROCESSING`. Use a lease, retry metadata, and expired-lease recovery.
5. **Outbox delivery:** processing is at-least-once. Every handler must be idempotent. Mark an event `PROCESSED` only after successful handling.
6. **Rider capacity:** increment `active_orders` once when an offer is accepted. Decrement it exactly once when an assigned order reaches `DELIVERED` or an eligible `CANCELLED` state.
7. **Offer history:** do not add `UNIQUE(order_id, rider_id)`. A rider may receive a later offer after all other candidates are exhausted. Prevent duplicate simultaneous pending offers with a partial unique index.
8. **Assignment:** an order has at most one assigned rider. Enforce this with transactional checks and database constraints where appropriate.
9. **Offer expiry:** acceptance after `expires_at` must fail with `409 Conflict`, even if the timeout worker has not run yet.
10. **Capacity:** never allow `active_orders > capacity`.
11. **Location freshness:** riders with no location ping for 60 seconds are offline. Refresh the Redis online TTL on every valid ping.
12. **Payment:** verify HMAC against the exact raw request body. Process each webhook event ID once.
13. **AI grounding:** AI must retrieve facts through allowlisted backend tools. Never let the model invent order status, rider location, or ETA.
14. **Authorization:** every order lookup and support tool must enforce customer ownership or an authorized restaurant/rider/admin role.

## Forbidden patterns
- No Kafka or other broker for this five-day build.
- No Java `synchronized` as a correctness or distributed-lock mechanism.
- No check-then-insert idempotency.
- No `UNIQUE(order_id, rider_id)` on rider offers.
- No holding database row locks while calling Gemini, Redis network operations, or external services.
- No trusting client-supplied order totals, payment status, rider identity, or role.
- No storing every five-second rider ping in PostgreSQL.
- No AI-generated status or ETA without verified tool data.
- No secrets committed to Git.

## Build and agent workflow
- Run `./mvnw test` after each completed task. Fix failures before proceeding.
- Run targeted tests during development, then the full suite.
- Keep changes small. Do not rewrite unrelated files.
- Add or update tests with every business-rule change.
- Use Flyway migrations for schema changes. Do not rely on Hibernate `ddl-auto=update`.
- Use environment variables for secrets and deployment-specific settings.
- Keep API JSON names exactly as defined in `CONTRACT.md`.
- When a task is complete, mark its checkbox in `TASKS.md` only after tests pass.
- If a required detail is missing, inspect the blueprint or existing code. Do not invent an API contract.
