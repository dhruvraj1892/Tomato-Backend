# Tomato Live — Backend

Food-delivery order dispatch, payment webhook verification, rider location tracking, live SSE tracking, and grounded AI customer support backend built with Spring Boot.

## Architecture Overview

```
Customer / Restaurant / Rider / Admin
                 │  (JWT Bearer Auth)
                 ▼
       Spring Boot REST & SSE API
   ┌─────────┬──────────┬──────────┬──────────┐
   │ Orders  │ Payments │  Riders  │ Support  │
   │ & Eval  │ Webhook  │ & Offers │ & Delay  │
   └────┬────┴────┬─────┴────┬─────┴────┬─────┘
        │         │          │          │
        ▼         ▼          ▼          ▼
  PostgreSQL 16 (Flyway)   Redis 7 (GEO, TTL, Lua)   Optional OpenAI-compatible LLM
  - orders & history       - riders:geo              - structured intent only
  - idempotency_keys       - riders:last_seen        - deterministic grounded facts
  - payment_events         - rider:heartbeat:<id>    - rule-based fallback
  - dispatch_offers        - rider:meta:<id>
  - outbox_events          - rider:locver:<id>
```

RabbitMQ 3.13 is provisioned in `docker-compose.yml` and wired into Spring Boot health checks. Currently, `OrderReadyOutboxProcessor` polls the PostgreSQL `outbox_events` table directly and invokes `DispatchService` outside the HTTP request transaction (see [Trade-offs and Known Limitations](#trade-offs-and-known-limitations)).

## Technology Stack

- **Java 21**
- **Spring Boot 4.2.1** (`webmvc`, `security`, `validation`, `data-jpa`, `data-redis`, `rabbitmq`, `flyway`, `actuator`)
- **PostgreSQL 16** with **Flyway** schema migrations (`V1__init_schema.sql`, `V2__add_customers_table.sql`)
- **Redis 7** (GEO indexing, heartbeat TTLs, atomic Lua scripts)
- **RabbitMQ 3.13** (infrastructure & management UI)
- **JJWT 0.13.0** (HS256 stateless JWT authentication)
- **SpringDoc OpenAPI 3.3.0** (Swagger UI at `/docs`)
- **Testcontainers** (PostgreSQL, Redis, RabbitMQ integration tests)

## Prerequisites

- **JDK 21**
- **Docker** and **Docker Compose** (for local infrastructure and Testcontainers integration tests)
- Maven Wrapper is included (`.\mvnw.cmd` on Windows, `./mvnw` on Linux/macOS)

## Environment Configuration

Copy `.env.example` to `.env` for local runs. `.env` and `.env.local` are ignored by Git — never commit real secrets.

| Variable | Default | Purpose |
| --- | --- | --- |
| `SERVER_PORT` | `8080` | HTTP server port |
| `DB_HOST` / `DB_PORT` / `DB_NAME` | `localhost` / `5432` / `tomato_live` | PostgreSQL connection |
| `DB_USERNAME` / `DB_PASSWORD` | `tomato` / *(empty)* | PostgreSQL credentials (`tomato_local_dev` in Compose) |
| `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` | `localhost` / `6379` / *(empty)* | Redis connection |
| `RABBITMQ_HOST` / `RABBITMQ_PORT` | `localhost` / `5672` | RabbitMQ connection |
| `RABBITMQ_USERNAME` / `RABBITMQ_PASSWORD` / `RABBITMQ_VHOST` | `tomato` / *(empty)* / `/` | RabbitMQ credentials (`tomato_local_dev` in Compose) |
| `JWT_SECRET` | *(required, ≥ 32 bytes)* | HS256 signing secret (fails fast if missing/too short) |
| `JWT_EXPIRATION_SECONDS` | `86400` | JWT token TTL in seconds |
| `JWT_ISSUER` | `tomato-live` | JWT issuer claim |
| `PAYMENT_WEBHOOK_SECRET` | *(required)* | HMAC-SHA256 webhook secret (`whsec_aiopen_r2_test` for eval) |
| `PAYMENT_WEBHOOK_TOLERANCE_SECONDS` | `300` | Replay window tolerance in seconds |
| `EVAL_ENABLED` | `false` | Enables `POST /api/eval/actors` when `true` |
| `DISPATCH_OFFER_TIMEOUT_SECONDS` | `30` | Offer acceptance timeout |
| `DISPATCH_RETRY_DELAY_SECONDS` | `5` | Outbox/expiry scheduler interval |
| `DISPATCH_RADII_METERS` | `3000,5000,10000` | Expanding dispatch search radii |
| `DISPATCH_MAX_RETRIES` | `60` | Max offer attempts per order |
| `LOCATION_OFFLINE_THRESHOLD_SECONDS` | `60` | Silence duration before a rider goes offline |
| `LOCATION_CLEANUP_INTERVAL_MS` | `15000` | Offline rider cleanup interval |
| `LOCATION_CITY_SPEED_MPS` | `6.94` | Average city speed used in ETA calculation |
| `LOCATION_ROAD_FACTOR` | `1.3` | Haversine-to-road multiplier used in ETA calculation |
| `TRACKING_EMITTER_TIMEOUT_MS` | `1800000` | SSE emitter timeout (30 min) |
| `TRACKING_HEARTBEAT_INTERVAL_MS` | `15000` | SSE heartbeat interval |
| `LLM_PROVIDER` | `none` | Set to `openai` to enable OpenAI-compatible intent classification |
| `LLM_API_KEY` | *(empty)* | Provider API key (never logged or returned) |
| `LLM_BASE_URL` | *(empty)* | Base URL (supports host, `/v1`, or full `/chat/completions`) |
| `LLM_MODEL` | *(empty)* | Model identifier |

## Starting Infrastructure & Application

### 1. Start PostgreSQL, Redis, and RabbitMQ

```powershell
docker compose up -d
docker compose ps
```

Services expose:
- PostgreSQL: `localhost:5432`
- Redis: `localhost:6379`
- RabbitMQ: `localhost:5672` (Management UI: `http://localhost:15672`)

### 2. Configure environment variables and run the app

On Windows PowerShell:

```powershell
$env:DB_PASSWORD="tomato_local_dev"
$env:RABBITMQ_PASSWORD="tomato_local_dev"
$env:JWT_SECRET="replace-with-a-random-secret-at-least-32-characters-long"
$env:PAYMENT_WEBHOOK_SECRET="whsec_aiopen_r2_test"
$env:EVAL_ENABLED="true"
.\mvnw.cmd spring-boot:run
```

On startup:
- Flyway automatically applies all migrations under `src/main/resources/db/migration/` (`V1__init_schema.sql`, `V2__add_customers_table.sql`).
- Hibernate validates the schema (`ddl-auto: validate`).
- Swagger UI is served at `http://localhost:8080/docs`.
- OpenAPI JSON is served at `http://localhost:8080/v3/api-docs`.
- Health check is served at `http://localhost:8080/actuator/health`.

## Database Migrations

Migrations are managed by Flyway (`spring.flyway.enabled: true`):
- `V1__init_schema.sql`: `users`, `restaurants`, `riders`, `orders`, `order_status_history`, `dispatch_offers`, `payment_events`, `idempotency_keys`, `outbox_events` (including CHECK constraints and partial unique indexes `uq_dispatch_offers_one_accepted_per_order` and `uq_dispatch_offers_one_pending_per_order`).
- `V2__add_customers_table.sql`: `customers` profile table sharing `users.id`.

## Running Tests

Run the full unit, security, and Testcontainers integration test suite (requires Docker running):

```powershell
.\mvnw.cmd test
```

## Authentication

All protected endpoints use stateless Bearer JWT tokens signed with HS256 (`Authorization: Bearer <token>`). Supported roles: `CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`.

Errors follow one consistent JSON shape (`ApiError`):

```json
{
  "timestamp": "2026-12-24T12:00:00Z",
  "status": 403,
  "error": "Forbidden",
  "code": "FORBIDDEN",
  "message": "...",
  "path": "/api/orders/...",
  "details": {}
}
```

When `EVAL_ENABLED=true`, provision test actors and valid JWTs via `POST /api/eval/actors`.

## API Reference

| Method | Path | Auth / Role | Notes |
| --- | --- | --- | --- |
| `POST` | `/api/eval/actors` | Public (if `EVAL_ENABLED=true`) | Provisions `riders`, `restaurants`, `customers` near `{lat, lng}` with JWTs |
| `POST` | `/api/orders` | `CUSTOMER` | Requires `Idempotency-Key` header; returns `201` with `id`, `status`, `total` |
| `GET` | `/api/orders/{id}` | Owning participant or `ADMIN` | Returns full order details |
| `POST` | `/api/orders/{id}/status` | Role-checked per transition | Enforces order state machine (`READY`, `PICKED_UP`, `DELIVERED`, `CANCELLED`) |
| `GET` | `/api/orders/{id}/track` | Owning participant or `ADMIN` | SSE (`text/event-stream`) with live updates and ETA |
| `POST` | `/api/payments/webhook` | Public + `X-Signature` HMAC | Verifies `t=<unix>,v1=<hex>` over `"<t>.<raw body>"`; idempotent |
| `POST` | `/api/riders/{id}/location` | Owning `RIDER` or `ADMIN` | Persists to PostgreSQL, then projects to Redis via version-guarded Lua |
| `GET` | `/api/riders/{id}/offers` | Owning `RIDER` or `ADMIN` | Returns `{"offers": [{"offer_id", "order_id"}]}` |
| `POST` | `/api/riders/{id}/offers/{offerId}/accept` | Owning `RIDER` or `ADMIN` | Atomic accept with locking, expiry handling, and capacity check (`204`) |
| `POST` | `/api/support/chat` | Owning `CUSTOMER` or `ADMIN` | Grounded customer support Q&A |
| `POST` | `/api/support/ask` | Owning `CUSTOMER` or `ADMIN` | Backward-compatible alias matching `PROJECT_SPEC.md` |
| `GET` | `/api/support/orders/{id}/delay-classification` | Owning `CUSTOMER` or `ADMIN` | Evidence-based delay classification |
| `GET` | `/docs` | Public | Swagger UI |
| `GET` | `/v3/api-docs` | Public | OpenAPI 3 specification |
| `GET` | `/actuator/health` | Public | Health probe (`db`, `redis`, `rabbit`) |

## Key Engineering Designs

### Order State Machine & Idempotency
- Legal transitions: `PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED`, plus role-constrained cancellations (`PLACED`, `ACCEPTED`, `READY` depending on role; customers cannot cancel after `READY` or after rider assignment).
- `PLACED → ACCEPTED` is forbidden via the status API and occurs **only** inside the verified `payment.succeeded` webhook transaction.
- `POST /api/orders` deduplicates by `(actor_id, endpoint, idempotency_key)` using a DB primary key and SHA-256 request payload hash. Concurrent duplicates roll back cleanly and replay the winning response; mismatched payloads return `409 IDEMPOTENCY_CONFLICT`.

### Payment Webhook Security
- Constant-time HMAC-SHA256 verification (`MessageDigest.isEqual`) over the exact raw request bytes (`"<t>.<raw_body>"`) runs **before** JSON parsing or DB writes.
- Timestamps outside `±PAYMENT_WEBHOOK_TOLERANCE_SECONDS` are rejected (`401 INVALID_WEBHOOK_SIGNATURE`).
- Exact `BigDecimal.compareTo` validates payment amount against order total.
- `provider_event_id` unique insert prevents duplicate processing across concurrent retries.

### Rider Location Tracking & Safe Offline Eviction
- Locations commit to PostgreSQL first (`Rider.version` increments), then project to Redis in `afterCommit` via an atomic Lua script (`UPDATE_LOCATION_SCRIPT`).
- A persistent `rider:locver:<id>` key prevents stale delayed `afterCommit` writes from overwriting newer locations or resurrecting evicted riders.
- `RiderOfflineCleanupScheduler` runs periodically when `app.location.cleanup-enabled=true` (disabled in `application-test.yaml`). Redis eviction uses an atomic Lua script (`EVICT_IF_STALE_SCRIPT`) that re-verifies `ZSCORE(riders:last_seen, riderId) <= cutoffMs` before deleting presence keys, and PostgreSQL uses `AND r.lastSeenAt <= :cutoff`. A concurrent fresh ping cannot be deleted or marked offline.

### Dispatch & Concurrency Protection
- Marking an order `READY` persists an `ORDER_READY` row in `outbox_events` inside the same transaction.
- `OrderReadyOutboxProcessor` and `DispatchOfferExpiryProcessor` run asynchronously via Spring scheduling.
- `DispatchService` expands search radii (`3000m → 5000m → 10000m`), skips previously offered riders, and creates at most one `PENDING` offer per order.
- `RiderOfferService.acceptOffer` enforces strict lock ordering (`Rider → DispatchOffer → Order`), durably expires overdue offers (`noRollbackFor = ApiException.class`) and triggers immediate retry, and is backed by PostgreSQL partial unique indexes (`uq_dispatch_offers_one_accepted_per_order`, `uq_dispatch_offers_one_pending_per_order`) plus `chk_riders_capacity_bounds`.

### Live Tracking (SSE) & ETA
- `GET /api/orders/{id}/track` sends an initial `tracking` snapshot, then pushes `order-status`, `rider-assigned`, `rider-location`, and `heartbeat` events.
- ETA uses Haversine distance × `road-factor` ÷ `city-speed-mps` rounded up to whole seconds (rider→restaurant→customer before pickup; rider→customer after pickup). ETA is `null` if no rider location exists and `0` for terminal orders.

### AI Customer Support & Delay Classification
- The sole backend tool `get_order_context` (`OrderSupportToolService`) enforces authorization **before** any LLM call and fetches real order, payment, restaurant prep progress, rider, Redis location, ETA, timestamps, and status history.
- The optional OpenAI-compatible client (`ConfiguredSupportLlmClient`) uses only JDK `HttpClient` and `LLM_*` env vars, with a 5-second timeout. It may only return one structured intent (`ORDER_STATUS`, `ORDER_LOCATION`, `RIDER_PICKUP`, `DELAY_EXPLANATION`).
- All factual customer answers are rendered deterministically from authorized backend data (preventing hallucinated statuses, rider details, or ETAs). Missing config, timeouts, HTTP errors, or malformed outputs fall back seamlessly to rule-based intent selection (`GROUNDED_FALLBACK`).
- Delay classification supports all seven categories: `RESTAURANT_PREPARATION_DELAY`, `RIDER_ASSIGNMENT_DELAY`, `RIDER_PICKUP_DELAY`, `DELIVERY_DELAY`, `PAYMENT_DELAY`, `NO_DELAY`, and `UNKNOWN`, with explicit `LOW`/`MEDIUM` confidence and `status_history` timestamp fallback.

## Trade-offs and Known Limitations

- **Outbox vs. RabbitMQ**: `OrderReadyOutboxProcessor` currently polls `outbox_events` and calls `DispatchService` directly rather than publishing through RabbitMQ. RabbitMQ is configured and health-checked so the transport can be swapped without changing the order transaction boundary.
- **Auth controller**: `SecurityConfig` permits `/api/auth/**`, but no login/signup endpoints are included; JWTs are minted by `POST /api/eval/actors` (`EVAL_ENABLED=true`).
- **Single-node SSE hub**: `OrderTrackingHub` holds active emitters in process memory. Horizontal scaling would require Redis Pub/Sub (or similar) to fan out updates across instances.
- **Delay heuristics**: `DELIVERY_DELAY` compares elapsed time since pickup against the current remaining `eta_seconds` plus grace period, so it is reported with `LOW` confidence rather than claiming a proven root cause.
- **Legacy compiler notices**: `RiderLocationStore.java` and `RiderLocationStoreTest.java` emit minor deprecation/unchecked compile notices from Spring Data Redis APIs.
