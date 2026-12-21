# CONTRACT.md — evaluator API contract

This file is the source of truth for externally tested routes and JSON fields.
Do not rename paths or response keys. Keep the required keys even if internal Java names differ.

## Conventions
- Base path: `/api`.
- JSON responses use `snake_case` where the contract specifies snake_case.
- Order JSON must always include `id`, `status`, and `total`.
- Rider offer JSON must use `offer_id` and `order_id`.
- Eval actor rider objects must include `id`, `token`, and `capacity`.
- Use UUIDs or strings consistently. Do not change ID representation after implementation starts.
- Use one consistent error response shape. Recommended fields: `timestamp`, `status`, `error`, `message`, `path`.
- Authentication: `Authorization: Bearer <JWT>`, except the signed payment webhook.
- Role checks and ownership checks apply to all protected routes.

## Required endpoints

### 1. Create order
`POST /api/orders`

Headers:
- `Authorization: Bearer <customer-token>`
- `Idempotency-Key: <opaque-client-key>`

Request fields should include the restaurant and order items required by the implementation. The server calculates `total`; never trust a client-supplied total.

Response must include:
```json
{
  "id": "ORD-...",
  "status": "PLACED",
  "total": 350.00
}
```
- Repeated key + same canonical request hash: return the original order.
- Repeated key + different request hash: `409 Conflict`.
- Claim key atomically with `INSERT ... ON CONFLICT DO NOTHING`.

### 2. Update order status
`POST /api/orders/{id}/status`

- Restaurant/admin authorization according to the transition.
- Enforce only legal transitions: `PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED`, plus explicitly defined cancellation rules.
- Payment must be `PAID` before `PLACED -> ACCEPTED`.
- When an assigned order reaches `DELIVERED` or an eligible `CANCELLED` state, decrement rider `active_orders` exactly once.
- Record each transition in the order event history and write relevant outbox events in the same transaction.

### 3. Rider location
`POST /api/riders/{id}/location`

- Rider JWT must identify the same rider, unless admin.
- Accept coordinate aliases listed below.
- Validate latitude in `[-90, 90]` and longitude in `[-180, 180]`.
- Update Redis GEO, latest-location hash, and online key with a 60-second TTL.
- Do not persist every ping to PostgreSQL.

Accepted coordinate field aliases:
- Latitude: `lat`, `latitude`.
- Longitude: `lng`, `lon`, `longitude`.

Example DTO:
```java
public record RiderLocationRequest(
    @JsonAlias({"lat", "latitude"}) double latitude,
    @JsonAlias({"lng", "lon", "longitude"}) double longitude
) {}
```
Use `@JsonAlias` on request DTOs. If the evaluator may send either naming style, support both in all relevant coordinate request DTOs, including eval `near`.

### 4. Accept rider offer
`POST /api/riders/{id}/offers/{offerId}/accept`

- Rider JWT must identify the same rider, unless admin.
- Accept only a `PENDING` offer where `now < expires_at` (use one consistent boundary rule).
- Lock order first, then rider.
- Confirm order has no rider and is still dispatchable.
- Confirm rider is online and `active_orders < capacity`.
- Assign the rider and update offer/order/capacity atomically.
- A late acceptance returns `409 Conflict`.

### 5. List rider offers
`GET /api/riders/{id}/offers`

Response:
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
- Return only offers visible to the authenticated rider.
- Preserve the exact keys `offer_id` and `order_id`.

### 6. Get order
`GET /api/orders/{id}`

Response must include at minimum:
```json
{
  "id": "ORD-101",
  "status": "READY",
  "total": 350.00
}
```
Additional useful fields are allowed, subject to authorization.

### 7. Live tracking
`GET /api/orders/{id}/track`

- Use Server-Sent Events (`text/event-stream`).
- Authorize the customer who owns the order, or an allowed operational role.
- Send an initial snapshot, then status/location updates.
- Event data should contain verified `status`, rider location when available, and `eta_minutes` when calculable.
- Mark stale/missing location as unavailable. Do not fabricate coordinates or ETA.

### 8. AI support
`POST /api/support/ask`

- Authenticated customer request. Enforce ownership of `order_id`.
- Request:
```json
{
  "order_id": "ORD-101",
  "question": "Where is my order?"
}
```
- Use Gemini through actual backend tool/function calls.
- Allowlisted tools should retrieve order details, order timeline, rider location/freshness, and delay evidence.
- The model must not directly query the database or Redis.
- Never invent status, location, ETA, payment state, or delay evidence.
- If tools return insufficient data or Gemini is unavailable, return a safe factual fallback.
- Support both “where is my order?” and “why is it late?” questions.

### 9. Payment webhook
`POST /api/payments/webhook`

Headers:
- `X-Signature: t=<unix-seconds>,v1=<hex-hmac-sha256>`

Body:
```json
{
  "id": "evt_123",
  "type": "payment.succeeded",
  "data": {
    "order_id": "ORD-101",
    "amount": 350.00
  }
}
```

Signature:
```text
HMAC-SHA256(
  key = WEBHOOK_SECRET,
  message = UTF8("<t>.<raw-body>")
)
```
- Verify against the exact raw request body bytes before JSON parsing.
- Use constant-time signature comparison.
- Enforce a bounded timestamp tolerance to reject stale/replayed signed requests.
- Store webhook `id` under a database unique constraint and process it once.
- Validate event type, order existence, and amount against the server-side order total.
- Deployment/test secret must be exactly:
```env
WEBHOOK_SECRET=whsec_aiopen_r2_test
```

### 10. Evaluation actor hook
`POST /api/eval/actors`

Enable with:
```env
ENABLE_EVAL_HOOKS=true
```

Request:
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

Response shape:
```json
{
  "riders": [
    {
      "id": "RIDER-1",
      "token": "<jwt>",
      "capacity": 2
    }
  ],
  "restaurants": [
    {
      "id": "REST-1",
      "token": "<jwt>"
    }
  ],
  "customers": [
    {
      "id": "CUSTOMER-1",
      "token": "<jwt>"
    }
  ]
}
```
- Keep the endpoint disabled when the flag is false.
- Create actor records in PostgreSQL.
- Seed every generated rider into Redis GEO near the supplied `near` coordinate with small deterministic/random jitter.
- Seed each rider's latest-location hash and online key with a 60-second TTL.
- Create restaurants near the supplied coordinate with jitter.
- Seed Redis before returning the response, so dispatch can work even if the evaluator marks an order `READY` before sending the first rider ping.
- The first valid rider ping must overwrite the seeded location.
- Do not return extra fields that break strict response comparisons unless the evaluator contract allows them.

## State and concurrency invariants tested indirectly by the API
- At most one rider per order.
- `active_orders <= capacity` at all times.
- A rider's active count increments once on acceptance.
- A rider's active count decrements once on delivery or eligible cancellation.
- Expired offers cannot be accepted, even before timeout processing.
- Re-offering the same rider later is allowed if all other eligible riders have been tried.
- Only one pending offer per `(order_id, rider_id)` at a time. Use a partial unique index, not a permanent history uniqueness constraint.
- Outbox events are claimed atomically and recovered after lease expiry.
- Location pings refresh the 60-second online TTL.

## Coordinate aliases: exact rule
Use these aliases on DTOs:
```java
@JsonAlias({"lat", "latitude"})
double latitude;

@JsonAlias({"lng", "lon", "longitude"})
double longitude;
```
`@JsonAlias` applies to deserialization. Keep the canonical Java fields stable and serialize responses with the exact contract naming strategy or explicit `@JsonProperty`.

## OpenAPI
- Swagger UI must be reachable at `/docs`.
- Include all required routes, security requirements, request/response examples, and SSE content type.
- Do not rename `/docs` to the default Swagger path.
