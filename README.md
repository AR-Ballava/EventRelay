# EventRelay

EventRelay accepts webhook events over HTTP, signs and delivers them asynchronously, and shows every recorded attempt in a live React console. It runs as six Java 21 services in a single operator workspace.

[GitHub Actions](https://github.com/AR-Ballava/EventRelay/actions/workflows/verify.yml) · [Benchmark results](docs/performance.md) · [Operations and deployment](docs/operations.md)

## Run locally

Install Java 21, Maven 3.9+, Node 22.12+ and Docker Compose v2 with Linux containers. Allow about 4 GB of Docker memory plus headroom for builds. From the repository root run

```sh
node scripts/start.mjs
```

This creates a local `.env` only if missing, packages the six services, builds React and starts the stack. Open [localhost:8280](http://localhost:8280) and enter the `RELAY_API_KEY` value from `.env`. The UI keeps it in memory until disconnect or reload. No credentials are bundled with the frontend.

1. Add an endpoint with the approved destination `http://receiver:8080/retry`. Save the displayed signing secret once.
2. Send a `payment.created` event. A test receiver returns 503 once, then 204. Inspect its attempt history.
3. Try `/reject` for a permanent 422, then replay from the event details. The receiver will reject it again. Use `/ok` for immediate success.
4. Stop with `docker compose down` and resume with `docker compose up -d --wait`. Named volumes retain state. Keep the original credentials with the volumes.

## Data flow

```mermaid
flowchart LR
    UI[React / API client] --> N[Nginx] --> G[Cloud Gateway]
    G --> R[(Redis)]
    G --> E[Endpoints]
    G --> I[Ingestion]
    E --> M[(MySQL)]
    I --> M
    M <--> D[Delivery]
    D <--> K[Kafka]
    D --> T[Webhook target]
    K --> A[Analytics]
    K --> W[Notifications]
    A --> L[(MongoDB)]
    G --> A
    G <-->|WebSocket| W
```

| Service | Responsibility |
| --- | --- |
| gateway | Spring Cloud Gateway, bearer authentication, shared Redis token bucket, body limits and WebSocket upgrade |
| endpoints | Flyway migrations, immutable destination registration, enable or pause, one-time signing secret display |
| ingestion | Durable acceptance, conflict detection, status lookup and dead-letter replay |
| delivery | MySQL dispatch leases, Kafka consumers, signed HTTP calls, circuit breakers, retries and result outbox |
| analytics | Idempotent MongoDB attempt documents, recent history and 30-day attempt counts |
| notifications | Kafka consumer group per replica, authenticated WebSocket fanout, bounded in-memory buffer |

Each service has its own executable JAR and image. Endpoints, ingestion and delivery deliberately share one relational schema so acceptance, dispatch and replay have transactional consistency. Apply backward-compatible migrations through endpoints before rolling out new consumers. [Spring Cloud compatibility](https://spring.io/projects/spring-cloud/) guides the Spring Boot and Cloud pairing.

## API

Use `Authorization: Bearer <RELAY_API_KEY>` on every request. The default token bucket permits 400 requests per second and a burst of 400 across the workspace. Configure `RELAY_RATE` in `.env`. Redis outages return 503 and exhausted tokens return 429 with `Retry-After`. Requests must have a known length and fit 72 KiB. Send `{}` for replay.

| Method | Path | Contract |
| --- | --- | --- |
| GET | /api/endpoints/targets | Exact approved destination URLs |
| POST | /api/endpoints | JSON `{"name":"Billing","url":"http://receiver:8080/ok"}` returns 201 with endpoint and signingSecret |
| GET | /api/endpoints?offset=0 | Newest 100 endpoints, secrets omitted |
| PATCH | /api/endpoints/{id} | JSON `{"enabled":false}` returns 204 |
| POST | /api/events | JSON and Idempotency-Key return 202 after SQL commit |
| GET | /api/events?status=DEAD&offset=0 | Newest 50 events, optional status and offset |
| GET | /api/events/{id} | Current authoritative event state |
| POST | /api/events/{id}/replay | Requeue a dead event with an enabled destination, or 409 |
| GET | /api/attempts?eventId={id} | Latest 100 attempts, optional event filter |
| GET | /api/summary | Counts by attempt outcome, including prior failures and replays |
| WS | /api/live | Offer protocols `relay` and `key.<RELAY_API_KEY>`. The gateway strips credentials and negotiates `relay`. |

After exporting the API key and an endpoint ID in your shell, submit a request with

```sh
curl -i http://localhost:8280/api/events \
  -H "Authorization: Bearer $RELAY_API_KEY" \
  -H "Idempotency-Key: invoice-101" \
  -H "Content-Type: application/json" \
  -d "{\"endpointId\":\"$ENDPOINT_ID\",\"type\":\"invoice.paid\",\"data\":{\"amount\":1250}}"
```

Reuse a key for retries of the same request. Keys are case-sensitive and workspace-wide, with up to 128 letters, digits or characters from `._:-`. A changed destination, type or serialized JSON object returns 409. Keep object field order stable. Payload data must be a JSON object of at most 64 KiB. The event ID remains stable across retries and replay. A 202 response confirms persistence only.

Wait for the WebSocket message `{"ready":true}` before submitting events that you want to observe live. Reconcile over HTTP on reconnect.

## Verification

Run these against a fresh local stack using the default demo targets. They create actual demo records.

```sh
mvn -B -ntp -f backend/pom.xml verify
mvn -B -ntp -f tests/pom.xml test
node scripts/live.mjs
node scripts/recovery.mjs
docker compose run --rm -T k6
docker compose run --rm -T k6 run -e MODE=paced /load.js
```

See [operations and delivery guarantees](docs/operations.md) and [performance measurements](docs/performance.md). This Compose configuration is a loopback development environment. It uses a single broker, one copy of each datastore and a trusted private network. Read the deployment checklist before exposing services.
