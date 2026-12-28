[EventRelay](../README.md) / Development · [Architecture](architecture.md) · [API](api.md) · [Operations](operations.md)

# Build, run and change EventRelay

The fastest path from a checkout is `node scripts/start.mjs`. This guide covers the underlying build, what each directory contains, how to change configuration and what to check if startup fails.

## Repository map

```text
EventRelay/
├── backend/                 Maven reactor for Java 21
│   ├── common/              Shared contracts, signing and configuration
│   ├── gateway/             WebFlux routing and Redis token bucket
│   ├── endpoints/           Endpoint registration and Flyway SQL migrations
│   ├── ingestion/           HTTP event acceptance, status and replay
│   ├── delivery/            Dispatch, Kafka consumption and signed HTTP
│   ├── analytics/           MongoDB history and outcome counts
│   └── notifications/       WebSocket fanout
├── frontend/                React console and Vite build
├── scripts/                 Bootstrap, demo receiver and runtime checks
├── tests/                   REST Assured Maven project and k6 scenarios
├── docs/                    Architecture, API, examples and runbooks
├── .github/workflows/       Verification pipeline
├── compose.yaml             Local topology, volumes and dependencies
├── Dockerfile               Reusable JRE image for one packaged service
└── nginx.conf               Static frontend, HTTP and WebSocket reverse proxy
```

## Prerequisites

Run these checks in a terminal before starting. Windows users can run the same commands in PowerShell 7. If an execution policy blocks the npm PowerShell shim, use `npm.cmd` for the npm commands.

```sh
java -version
mvn -version
node --version
npm --version
docker version
docker compose version
```

- Both Java and Maven should report JDK 21. If they differ, check `JAVA_HOME` and the executable search path. Use Maven 3.9 or newer.
- Node 22.12+ supplies the APIs used by the demo and smoke tests. npm installs from [the lockfile](../frontend/package-lock.json).
- Docker must report a running **server** with Linux containers. Use Compose v2 with `--wait` support. The first build needs access to Maven Central, npm and container registries.
- The demo binds only `127.0.0.1:8280`. Use `http://localhost:8280` in the browser so the origin matches the WebSocket configuration. Give Docker at least 4 GB and extra headroom for simultaneous builds and load tests.

## Manual startup

From the repository root, run these steps individually to isolate build failures.

```sh
node scripts/init.mjs
mvn -B -ntp -f backend/pom.xml package
npm --prefix frontend ci
npm --prefix frontend run build
docker compose config -q
docker compose up -d --build --wait --wait-timeout 300
docker compose ps -a
```

1. [init.mjs](../scripts/init.mjs) writes four random credentials only if `.env` is missing. It does not fill missing entries in an existing file.
2. Maven tests and packages the common library and executable service JARs. Each image copies `backend/<service>/target/<service>.jar`. Build the JARs before the images.
3. Vite writes `frontend/dist`. Nginx mounts that directory read-only and proxies `/api/` to the gateway.
4. Compose starts MySQL, Redis, MongoDB, Kafka and the demo receiver. The one-shot `broker-init` job prepares the Kafka volume and should exit with code 0.
5. Endpoints runs Flyway before ingestion and delivery start. Delivery declares the Kafka topics. Analytics and notifications start after delivery is healthy. Nginx waits for the public API routes' services.

Open [the console](http://localhost:8280), enter the local API key and run `node docs/examples/trace.mjs`. A successful run prints a 503 retry and a 204 delivery. A bare `GET /api/endpoints` should return 401. This confirms the request reached the gateway.

## Configuration

The values below come from the root `.env` or shell environment. Keep credentials out of source control, screenshots and CI logs. Use `docker compose config -q` to validate configuration without printing interpolated secrets.

| Variable | Default or origin | Purpose |
| --- | --- | --- |
| `RELAY_API_KEY` | Generated | Shared bearer credential. 32–128 letters, digits, hyphens or underscores. |
| `RELAY_MASTER` | Generated | Derives the per-endpoint signing keys. Must match across endpoints and delivery. |
| `MYSQL_PASSWORD` | Generated | Password for the application database user `relay`. |
| `MYSQL_ROOT_PASSWORD` | Generated | Bootstrap credential for the local MySQL volume. |
| `RELAY_RATE` | `400` | Shared requests per second and maximum bucket capacity. Positive integer. |
| `RELAY_ORIGIN` | `http://localhost:8280` | Exact allowed WebSocket browser origin. |
| `RELAY_TARGETS` | Four demo receiver URLs | Comma-separated list of exact approved webhook URLs. |

A real destination must be an exact HTTPS URL with a host and no user info, query or fragment. Only the four predefined local receiver paths may use HTTP. [TargetPolicy](../backend/common/src/main/java/com/eventrelay/common/TargetPolicy.java) runs both at registration and before sending. Replacing the default list disables the demo flows unless their URLs remain in the list. Pause and drain existing destinations before removing them.

After changing `.env`, run `docker compose up -d --wait --wait-timeout 300`. A container restart alone does not replace its environment. Preserve credentials across restarts. Changing bootstrap passwords in a file does not update an initialized MySQL volume.

### Internal settings

[Shared Spring properties](../backend/common/src/main/resources/relay.properties) define defaults for Kafka, the JDBC pool, graceful shutdown and Actuator. The Compose file sets container-specific values. The following overrides must be passed into the relevant container, for example through a local Compose override file. Adding an arbitrary key to `.env` alone does not inject it.

| Setting | Default | Scope |
| --- | --- | --- |
| `relay.poll-ms` | 100 ms | Delivery scheduling delay after dispatch and outbox passes |
| `relay.replicas` | 1 | Replication factor when creating Kafka topics. Requires enough brokers. |
| `spring.kafka.listener.concurrency` | 3 | Delivery and analytics. Notifications explicitly uses one listener. |
| `spring.datasource.hikari.maximum-pool-size` | 8 | Per SQL service. Size all instances against MySQL connection capacity. |
| `JAVA_TOOL_OPTIONS` | See [Dockerfile](../Dockerfile) | JVM limits tuned for a small local stack |

## Development loop

For a Java-only change, rebuild just the module and its dependencies. Example for delivery with the rest of the stack already healthy.

```sh
mvn -B -ntp -f backend/pom.xml -pl delivery -am package
docker compose up -d --build --no-deps --wait delivery
docker compose logs --tail 60 delivery
```

Rebuild all consuming modules when changing `common`. Add a new numbered migration under [db/migration](../backend/endpoints/src/main/resources/db/migration) for SQL changes. Preserve the checksums of previously applied migrations.

For a frontend change, run `npm --prefix frontend run build` and refresh the local Nginx page. `npm --prefix frontend run dev` starts Vite alone for UI work. The configured stack supplies the same-origin API and WebSocket proxy. A standalone Vite or static deployment does not start the Java backend.

| Task | Command |
| --- | --- |
| Check containers and the one-shot initializer | `docker compose ps -a` |
| Stream worker logs | `docker compose logs -f --tail 60 delivery` |
| Stop without removing containers | `docker compose stop` |
| Resume existing containers | `docker compose start` |
| Remove local containers while preserving named volumes | `docker compose down` |
| Recreate containers from built images | `docker compose up -d --wait --wait-timeout 300` |

MySQL, MongoDB and Kafka use named volumes. Redis tokens and the demo receiver's list of IDs are transient. Avoid volume deletion when diagnosing a startup failure.

## Test strategy

| Layer | Proof | Limit |
| --- | --- | --- |
| [Java unit tests](../backend/common/src/test/java/com/eventrelay/common/ContractsTest.java) | Exact destinations, independent signature fixture, [gateway checks](../backend/gateway/src/test/java/com/eventrelay/gateway/AccessTest.java) and [backoff](../backend/delivery/src/test/java/com/eventrelay/delivery/RetryPolicyTest.java) | No external infrastructure |
| [REST Assured](../tests/src/test/java/RelayTest.java) | Eight simultaneous submissions converge on one event, changed requests conflict, disabled destinations block new work, retry and replay are recorded | Runs against the local demo stack |
| [WebSocket check](../scripts/live.mjs) | Waits for readiness, submits a unique event and matches the delivered frame | Does not test sustained fanout |
| [Lease recovery](../scripts/recovery.mjs) | Inserts an expired in-flight event and checks automatic recovery | Simulates stored state after a crash |
| [k6](../tests/load.js) | Constant arrival and paced 100-user scenarios | Measures ingestion latency against an internal test receiver |

The [README](../README.md#build-and-verify) lists the test commands. Run the [benchmarks](performance.md) separately from functional checks to avoid polluting the timing results. The [CI workflow](../.github/workflows/verify.yml) runs a fresh Compose stack on Ubuntu and tears it down when finished.

## Troubleshooting

| Symptom | First check | Next step |
| --- | --- | --- |
| Cannot connect to Docker | `docker version` | Start the Linux engine, wait for server details and retry. |
| Missing JAR during image build | `mvn -version` | Use JDK 21 and run Maven package before Compose build. |
| Empty page or missing assets | `frontend/dist/index.html` | Build the frontend and refresh the page. |
| API returns 401 | Local `RELAY_API_KEY` | Use the workspace key, not a receiver secret. Reconnect after rotation. |
| Console stays on polling | Browser origin and `docker compose logs notifications gateway` | Use the exact local origin and check that the reverse proxy supports upgrades. |
| Events stay pending | `docker compose logs --tail 80 delivery kafka` | Check broker availability, SQL health and the oldest due event. |
| Delivered event has no history yet | `docker compose logs --tail 80 analytics mongo` | Check MongoDB health and consumer lag. Refresh after the projection catches up. |
| Load test exceeds thresholds | `docker stats --no-stream` | Inspect CPU, memory and pool waits. Compare with the [recorded environments](performance.md). |

For queue queries, signature validation and public deployment requirements, use the [runbook](operations.md).
