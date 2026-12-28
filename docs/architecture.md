[EventRelay](../README.md) / Architecture · [API](api.md) · [Development](development.md) · [Operations](operations.md)

# How EventRelay delivers a webhook

A checkout service needs to notify billing after a payment. Billing might be slow, temporarily offline or unable to accept a particular payload. EventRelay separates two questions the checkout service needs answered.

| Question | Evidence |
| --- | --- |
| Did EventRelay accept my request? | HTTP 202 and an event ID after a MySQL write |
| Has billing acknowledged the webhook? | A `DELIVERED` event after a 2xx response, with individual attempts recorded in MongoDB |

The system runs six executable Spring Boot applications. The [common module](../backend/common) contains shared contracts, signing, destination checks and configuration. It has no process of its own.

![EventRelay service map](assets/architecture.svg)

## Follow one payment

The [runnable example](examples/trace.mjs) uses a receiver that fails its first request. In the diagram, **Delivery** includes the scheduler and the Kafka consumers in the same application. **API** combines the gateway and ingestion for readability.

```mermaid
sequenceDiagram
    autonumber
    participant C as Checkout
    participant A as API
    participant S as MySQL
    participant D as Delivery
    participant K as Kafka
    participant R as Billing
    C->>A: POST /api/events with request key
    A->>S: Insert if endpoint is enabled
    S-->>A: Committed
    A-->>C: 202 and event ID
    loop Each due attempt
        D->>S: Claim due row and commit dispatch token
        D->>K: Publish ID and token
        K-->>D: Deliver job to consumer
        D->>S: Exchange token for worker lease
        D->>R: Signed POST with stable Webhook-Id
        alt First call fails
            R-->>D: 503
            D->>S: Commit RETRY, next due time and outbox row
        else Retry succeeds
            R-->>D: 204
            D->>S: Commit DELIVERED and outbox row
        end
        D->>K: Acknowledge job
        D->>K: Publish committed attempt from outbox
        K-->>D: Confirm publish
        D->>S: Delete claimed outbox row
    end
```

The outbox publisher runs on its own schedule. After the SQL commit, Kafka acknowledgment and result publication can occur in either order. Analytics and notifications consume the result independently. A WebSocket update can arrive before the history query includes the new attempt.

### Why write to MySQL before Kafka?

The normal acceptance path is one conditional insert into `events`. The row stores both the payload and the time the event becomes eligible for dispatch. This avoids a window where the API could commit an event and then lose its Kafka publish. A failed publish leaves the job scheduled for another pass. See [Events.accept](../backend/ingestion/src/main/java/com/eventrelay/ingestion/Events.java) and [Dispatcher.dispatch](../backend/delivery/src/main/java/com/eventrelay/delivery/Dispatcher.java).

Kafka distributes jobs across consumers and fans out recorded outcomes. Publishing a job sends only the event ID and a dispatch token. A consumer fetches the payload after it owns the lease. The signing master stays in the endpoint and delivery services.

**Trade-off.** Endpoints, ingestion and delivery can be packaged and deployed separately, but they share a schema. Coordinating schema changes is necessary. Their ability to progress also depends on MySQL availability and capacity.

## Event state machine

```mermaid
stateDiagram-v2
    [*] --> PENDING: Accepted
    PENDING --> IN_FLIGHT: Worker claims token
    IN_FLIGHT --> DELIVERED: HTTP 2xx
    IN_FLIGHT --> RETRY: Temporary failure
    IN_FLIGHT --> RETRY: Open circuit or expired lease
    RETRY --> IN_FLIGHT: Due job claimed
    IN_FLIGHT --> DEAD: Permanent failure or budget exhausted
    DEAD --> PENDING: Operator replay
    DELIVERED --> [*]
```

| Decision | Effect |
| --- | --- |
| 2xx | Mark delivered and clear the due date. |
| Network error, 408, 425, 429 or 5xx | Schedule retries after 2, 4, 8 and 16 seconds plus 0–50% integer jitter. The fifth failed attempt ends the cycle. |
| Other HTTP response, including redirects | Record a terminal failure. The client never follows redirects. |
| Target disabled or removed from the allowlist | Record a dead attempt with internal code `-1` without sending HTTP. |
| Circuit open | Defer for 15 seconds without recording an attempt or consuming the retry budget. |
| Replay | Require a dead event and enabled endpoint. Keep the event ID and lifetime attempt count. Reset the retry budget. |

[Sender](../backend/delivery/src/main/java/com/eventrelay/delivery/Sender.java) maintains a Resilience4j circuit breaker per URL **within each delivery process**. It evaluates a 20-call window after at least 10 calls. At 60% transient failures it opens for 15 seconds, then permits two probes. Permanent 4xx responses generally indicate a request problem and do not count toward the breaker. The connect and request timeouts are two and five seconds respectively.

## Storage model

```mermaid
erDiagram
    ENDPOINTS ||--o{ EVENTS : receives
    EVENTS ||..o{ OUTBOX : produces
    EVENTS ||..o{ ATTEMPTS : records
    ENDPOINTS {
        char id PK
        varchar name
        varchar url
        boolean enabled
        datetime created_at
    }
    EVENTS {
        char id PK
        binary request_key UK
        char endpoint_id FK
        varchar event_type
        text payload
        enum status
        int attempts
        int retry_count
        datetime next_at
        char lease
        datetime created_at
    }
    OUTBOX {
        bigint seq PK
        varchar topic
        char event_id
        text message
        datetime available_at
        char claim
    }
    ATTEMPTS {
        string id PK
        string eventId
        string endpointId
        string type
        int number
        string status
        int httpCode
        long durationMs
        instant occurredAt
    }
```

This is a logical model. The solid relationship is a SQL foreign key. Dotted relationships are references by ID. The MongoDB attempt ID is `<event-id>:<attempt-number>`. MongoDB stores it as `_id`, so duplicate outcome messages replace the same record.

- [V1](../backend/endpoints/src/main/resources/db/migration/V1__relay.sql) creates the MySQL tables. A case-sensitive binary request key enforces idempotency across the workspace. The due index starts with `next_at`, and the status index supports filtered event lists.
- [V2](../backend/endpoints/src/main/resources/db/migration/V2__outbox_claim.sql) indexes outbox claims and sequence numbers so a publisher can find its batch.
- [History](../backend/analytics/src/main/java/com/eventrelay/analytics/History.java) creates MongoDB indexes for event history, status and 30-day expiry. MySQL events and request keys have no automatic expiry.
- [Access](../backend/gateway/src/main/java/com/eventrelay/gateway/Access.java) runs an atomic Lua token bucket in Redis. Gateway replicas use Redis time and the same workspace bucket. The key expires after five idle seconds.

## Kafka topology

The delivery service declares three topics. All use the event ID as the record key. Local replication is one. Event ordering across IDs is unspecified.

| Topic | Partitions | Value | Consumers |
| --- | ---: | --- | --- |
| `relay.requests.v1` | 12 | Dispatch token | `delivery-v1` workers |
| `relay.attempts.v1` | 6 | [Attempt JSON](../backend/common/src/main/java/com/eventrelay/common/Attempt.java) | `analytics-v1` and one `feed-<uuid>` group per notifications replica |
| `relay.dead.v1` | 3 | Terminal attempt metadata | Operator inspection. Replay uses the MySQL event. |

[Kafka defaults](../backend/common/src/main/resources/relay.properties) disable auto-commit and use manual immediate acknowledgment. Delivery and analytics default to three consumers per instance. Notifications uses one per instance with a new group starting at the latest offsets, so each replica can reach its own connected browsers. The worker acknowledges after processing or rejecting a stale token. Analytics acknowledges after persistence. Notifications acknowledges after handing off a best-effort update.

## What survives a crash?

| Failure window | Recovery mechanism | Remaining risk |
| --- | --- | --- |
| SQL commits, client misses the 202 | Retry with the original request key. | A fresh key can create a second event. |
| Dispatcher claims a row but publishing fails | A due date 60 seconds ahead allows redispatch. | Kafka may receive duplicate records. Only a current token can claim the row. |
| Consumer claims a job and stops | Another dispatcher can recover the event after its 30-second lease. | A remote side effect may already have happened. |
| HTTP succeeds before the worker commits | The same event can be sent again with a fresh timestamp and signature. | The receiver must deduplicate by webhook ID. |
| Result commits, worker misses acknowledgment | The old token can no longer claim the job. The outbox still holds the result. | A repeated result publication can produce duplicate live updates. |
| MongoDB is unavailable | Analytics retries storage failures. MySQL remains the source for current status. | Long outages can exceed Kafka retention. |
| Browser falls behind | The bounded queue drops old updates. The console refetches via REST. | WebSocket messages are transient. |

The [dispatcher](../backend/delivery/src/main/java/com/eventrelay/delivery/Dispatcher.java) claims up to 256 rows with `FOR UPDATE SKIP LOCKED`. The [worker](../backend/delivery/src/main/java/com/eventrelay/delivery/Worker.java) conditionally updates only the row matching its lease. Both release SQL locks before calling Kafka or a receiver. The receiver's change and the worker's result are separate commits, which leaves room for duplicate delivery.

## How the project was built

Follow the commits in order to see how each layer changed the running system.

| Stage | Implementation |
| --- | --- |
| 1 · Services | [Build the Maven reactor and signing contracts](https://github.com/AR-Ballava/EventRelay/commit/7ce3d18) |
| 2 · Acceptance | [Add authenticated routing, schema migrations and idempotency](https://github.com/AR-Ballava/EventRelay/commit/9b0e062) |
| 3 · Reliability | [Implement leased jobs, bounded retries and the outcome outbox](https://github.com/AR-Ballava/EventRelay/commit/7e43353) |
| 4 · Visibility | [Project attempts into MongoDB and stream updates](https://github.com/AR-Ballava/EventRelay/commit/9e535ab) |
| 5 · Integration | [Bring up Compose and exercise the APIs](https://github.com/AR-Ballava/EventRelay/commit/413437f) · [Connect React](https://github.com/AR-Ballava/EventRelay/commit/8f649c1) |
| 6 · Verification | [Exercise lease recovery in CI](https://github.com/AR-Ballava/EventRelay/commit/1e7e9f1) |
| 7 · Measurement | [Reduce SQL round trips after pool timeouts](https://github.com/AR-Ballava/EventRelay/commit/a8fe55c) · [Signal WebSocket readiness and test 100 active users](https://github.com/AR-Ballava/EventRelay/commit/f3968c7) |

Next, [trace a real request](api.md) or [reproduce the load tests](performance.md).
