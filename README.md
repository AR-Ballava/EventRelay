<h1 align="center">
  <img src="docs/assets/eventrelay.svg" width="100%" alt="EventRelay — Distributed webhook delivery. A payment.created event goes from 202 Accepted through a 503 retry to 204 Delivered.">
</h1>

<p align="center">
  <a href="https://github.com/AR-Ballava/EventRelay/actions/workflows/verify.yml"><img src="https://github.com/AR-Ballava/EventRelay/actions/workflows/verify.yml/badge.svg?branch=main" alt="Verify EventRelay on main"></a>
  <a href="backend/pom.xml"><img src="https://img.shields.io/badge/Java-21-215681?style=flat" alt="Java 21"></a>
  <a href="backend/pom.xml"><img src="https://img.shields.io/badge/Spring_Boot-4.1.4-40843b?style=flat" alt="Spring Boot 4.1.4"></a>
  <a href="compose.yaml"><img src="https://img.shields.io/badge/Kafka-4.1.1-293a52?style=flat" alt="Apache Kafka 4.1.1"></a>
  <a href="frontend/package.json"><img src="https://img.shields.io/badge/React-19-176b83?style=flat" alt="React 19"></a>
</p>

<p align="center">
  <a href="#quickstart">Quickstart</a> ·
  <a href="docs/engineering-notes.md">Engineering notes</a> ·
  <a href="#architecture">Architecture</a> ·
  <a href="docs/api.md">API guide</a> ·
  <a href="docs/openapi.yaml">OpenAPI</a> ·
  <a href="docs/performance.md">Benchmarks</a> ·
  <a href="docs/operations.md">Operations</a>
</p>

**EventRelay is a Java 21 webhook delivery service.** A checkout can finish while a worker retries a failed notification to billing. Each event has a stable ID, a signed payload and an attempt history.

**Project owner** · [Ballava Tandi](https://github.com/AR-Ballava) · [How the project evolved](docs/architecture.md#how-the-project-was-built) · [Test results](https://github.com/AR-Ballava/EventRelay/actions/workflows/verify.yml)

### Eight submissions, one event, two delivery attempts

What happens if checkout loses the response and retries while billing is down? The [executable example](docs/examples/trace.mjs) submits the same `payment.created` request eight times concurrently. All eight responses carry the same event ID. Billing returns **503**, then **204**. The distinction matters. The database can prevent duplicate submissions, but the receiver still has to handle repeat HTTP calls.

You can inspect these three decisions directly in the source.

- [The SQL that decides which request wins](docs/engineering-notes.md#eight-clients-race-to-insert-one-event) and why the original transaction changed after connection pool timeouts.
- [The crash window after a successful HTTP response](docs/engineering-notes.md#billing-commits-and-the-worker-crashes) and what a worker lease can actually protect.
- [A WebSocket test that passed on retry](docs/engineering-notes.md#the-socket-opened-before-the-subscriber-was-ready) and the difference between a connection and a subscription.

![EventRelay console showing delivery totals, a scheduled retry, a successful delivery and a dead letter from local integration tests](docs/assets/console.png)

## Quickstart

Install **JDK 21**, **Maven 3.9+**, **Node.js 22.12+** with npm, and **Docker Compose v2** with Linux containers. Start Docker and leave port `8280` free. Allow at least 4 GB of Docker memory plus build headroom.

```sh
git clone https://github.com/AR-Ballava/EventRelay.git
cd EventRelay
node scripts/start.mjs
```

The [startup script](scripts/start.mjs) generates local credentials on first use, tests and packages six Spring Boot services, builds React and waits for Compose health checks. The first run downloads dependencies and container images.

1. Open **[localhost:8280](http://localhost:8280)**. Copy the value of `RELAY_API_KEY` from the generated `.env` file into **Workspace API key**. Click **Connect**.
2. Click **Add endpoint**, enter `Billing sandbox` and select `http://receiver:8080/retry`. Save the signing secret when it appears. Click **Done**.
3. Choose **Send event**, select the new endpoint and submit the default `payment.created` payload. Watch the first attempt return **503** and the second return **204**. [View the attempt history](docs/assets/retry.png).

Prefer the terminal? Run this from the repository root after startup. The [example](docs/examples/trace.mjs) creates its own demo endpoint and checks the IDs, attempt numbers, HTTP responses and final states. The [CI workflow](.github/workflows/verify.yml) runs the same example.

```sh
node docs/examples/trace.mjs
```

```text
8 submissions returned HTTP 202 with one event ID: <event-id>
Changed request + same key returned HTTP 409
#1  HTTP 503  RETRY
#2  HTTP 204  DELIVERED
```

| Demo destination | Receiver behavior | What to inspect |
| --- | --- | --- |
| `/ok` | Returns 204 | One completed attempt |
| `/retry` | Returns 503 once per event ID, then 204 | Backoff and recovery |
| `/reject` | Always returns 422 | Open a dead letter and click **Replay event**. A second rejection appears under the same ID. |
| `/load` | Returns 204 | Isolated destination for k6 |

Use `docker compose down` to stop and `docker compose up -d --wait --wait-timeout 300` to resume. Keep `.env` with the existing volumes. See [setup and troubleshooting](docs/development.md) for manual builds and recovery.

## Architecture

![Service map showing the gateway, Redis quota, ingestion, endpoint management, shared MySQL, delivery workers, a receiver, Kafka, analytics with MongoDB and WebSocket notifications](docs/assets/architecture.svg)

The map follows writes and delivery. The gateway also routes history queries to analytics and WebSocket upgrades to notifications. Only Nginx publishes a host port.

| Service | What it owns | Start reading here |
| --- | --- | --- |
| Gateway | Bearer authentication, Redis token bucket, size limits and routing | [Access.java](backend/gateway/src/main/java/com/eventrelay/gateway/Access.java) · [Routes.java](backend/gateway/src/main/java/com/eventrelay/gateway/Routes.java) |
| Endpoints | Approved URLs, signing secrets, pause and resume, schema migrations | [Endpoints.java](backend/endpoints/src/main/java/com/eventrelay/endpoints/Endpoints.java) |
| Ingestion | Idempotent event acceptance, status and replay | [Events.java](backend/ingestion/src/main/java/com/eventrelay/ingestion/Events.java) |
| Delivery | Due jobs, Kafka records, signed HTTP requests, retries and dead letters | [Dispatcher.java](backend/delivery/src/main/java/com/eventrelay/delivery/Dispatcher.java) · [Worker.java](backend/delivery/src/main/java/com/eventrelay/delivery/Worker.java) |
| Analytics | MongoDB attempt history and 30-day outcome counts | [History.java](backend/analytics/src/main/java/com/eventrelay/analytics/History.java) |
| Notifications | Live attempt updates for connected browsers | [Feed.java](backend/notifications/src/main/java/com/eventrelay/notifications/Feed.java) |

### What happens when something fails?

- **The caller times out.** Submit the same request with the same `Idempotency-Key`. A unique MySQL key returns the original event ID, even across concurrent submissions. Changing the request returns 409.
- **Kafka is unavailable.** The accepted event stays in MySQL. A dispatcher can publish it again when its claim expires.
- **A worker crashes.** Another worker can recover the job after its lease expires. A stale worker cannot overwrite the new result.
- **A destination keeps failing.** Exponential backoff with jitter spreads retries. A circuit breaker defers calls to an unhealthy URL. A terminal failure goes to `relay.dead.v1` and becomes replayable.
- **The browser disconnects.** Reconnect and read event state from MySQL through the API. MongoDB keeps the recorded attempt history for 30 days.

> [!IMPORTANT]
> Delivery is **at least once**. A receiver may process a webhook just before the worker crashes. Verify the signature and deduplicate by `Webhook-Id` before applying a business change. See the [receiver example](docs/operations.md#verify-incoming-webhooks).

Explore the [request sequence, state transitions and storage model](docs/architecture.md), or follow [how we built the project, commit by commit](docs/architecture.md#how-the-project-was-built).

## Measured performance

Two 30-second k6 scenarios ran against the complete stack on one GitHub-hosted Ubuntu runner. The latency below measures the time to accept an event through the HTTP API.

| Scenario | Accepted | API p95 | HTTP failures |
| --- | ---: | ---: | ---: |
| 250 arrivals/s, up to 100 virtual users | 7,500 / 7,500 | 178.29 ms | 0 |
| 100 active virtual users, paced every 400 ms | 7,501 / 7,501 | 23.13 ms | 0 |

**All 15,001 events reached the local test receiver.** The first check after the load window found 13,433 delivered. The remainder drained within two more five-second checks. The second scenario used a warm stack. Local Docker Desktop runs under memory pressure missed the latency target.

[Inspect the CI run](https://github.com/AR-Ballava/EventRelay/actions/runs/52354787814/job/161931327854) · [Reproduce the tests and review limitations](docs/performance.md)

## Build and verify

Run these commands from the repository root with the default local stack running. Integration checks create demo data.

| Command | What it verifies |
| --- | --- |
| `mvn -B -ntp -f backend/pom.xml verify` | Builds all services and tests signing, destination validation, gateway checks and retry policy |
| `npm --prefix frontend run build` | Produces the Vite bundle served by Nginx |
| `mvn -B -ntp -f tests/pom.xml test` | REST Assured exercises authentication, concurrent submissions, retries, pause and replay |
| `node scripts/live.mjs` | Correlates a WebSocket message with a new event |
| `node scripts/recovery.mjs` | Recovers a synthetic job with an expired worker lease |

The [verification workflow](.github/workflows/verify.yml) builds the project and runs the integration checks on pushes and pull requests. Run it manually to include both benchmarks.

## Documentation

| If you want to… | Read |
| --- | --- |
| Review three failure cases and the code behind them | [Engineering notes](docs/engineering-notes.md) |
| Understand how the six services were built and why they share some state | [Architecture and build history](docs/architecture.md) |
| Submit, trace and replay an event from a client | [API guide](docs/api.md) · [Importable OpenAPI contract](docs/openapi.yaml) |
| Change a service, configure the stack or diagnose startup | [Development guide](docs/development.md) |
| Verify signatures, monitor the queue or plan a deployment | [Operations runbook](docs/operations.md) |
| Evaluate throughput and latency | [Benchmark report](docs/performance.md) |

**Deployment scope.** The supplied Compose stack serves one trusted workspace on loopback. A standalone frontend deployment needs a connected API and WebSocket gateway. Review the [public deployment checklist](docs/operations.md#before-a-public-deployment) before exposing the stack.
