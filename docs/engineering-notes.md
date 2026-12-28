[EventRelay](../README.md) / Engineering notes · [Architecture](architecture.md) · [Benchmarks](performance.md)

# Three failure cases in EventRelay

The same payment can show up eight times at the API, twice at the receiver and once in the events table. The useful question is which part of the system can tell those copies apart.

## Eight clients race to insert one event

Imagine checkout times out while sending `payment.created`. A second request arrives before the first one finishes. Checking for an existing event and then inserting is unsafe on its own. Both requests can observe an empty result.

The [migration](../backend/endpoints/src/main/resources/db/migration/V1__relay.sql) gives MySQL the final say with a unique `VARBINARY(128)` request key. The [current acceptance path](../backend/ingestion/src/main/java/com/eventrelay/ingestion/Events.java) uses one statement for a new, valid event.

```sql
INSERT INTO events(id,request_key,endpoint_id,event_type,payload,created_at)
SELECT ?,?,id,?,?,? FROM endpoints WHERE id=? AND enabled=TRUE
```

| What MySQL reports | What ingestion does |
| --- | --- |
| One row inserted | Return 202 with the newly committed ID. The row is already eligible for dispatch. |
| Duplicate key | Read the original event. Return its current state if the endpoint, type and serialized data match. Otherwise return 409. |
| No enabled endpoint matched | Check for an existing request first. An exact retry can still succeed after a pause. A new request gets 409 for a paused endpoint or 404 for a missing one. |

**Why change the original transaction?** The [original code](https://github.com/AR-Ballava/EventRelay/blob/9b0e062/backend/ingestion/src/main/java/com/eventrelay/ingestion/Events.java) took a shared lock on the endpoint, performed an upsert and read the event back under a lock. During a local load test, Hikari reported all eight connections busy and callers waiting. Only 532 of 759 attempted submissions returned 202.

[The change](https://github.com/AR-Ballava/EventRelay/commit/a8fe55c) removed two round trips from the normal insert path and mapped temporary database pressure to HTTP 503. Duplicate requests still cost a read. The local machine continued to miss the latency threshold. The [successful hosted runs](performance.md) used different resources, so they cannot isolate the performance gain from this SQL change.

**Reproduce it.** Run `node docs/examples/trace.mjs` against the demo stack. It checks eight matching IDs and a conflicting ninth submission. The [REST Assured test](../tests/src/test/java/RelayTest.java) also pauses the endpoint and checks what happens to an existing request key versus a new one.

## Billing commits and the worker crashes

Suppose billing saves an invoice and replies 204. The delivery process exits before it can save the result. MySQL still shows `IN_FLIGHT`. Can another worker safely retry?

| Time | EventRelay | Billing |
| --- | --- | --- |
| T+0 | Worker A exchanges a dispatch token for lease A. | No change yet. |
| T+1 s | Worker A sends the webhook, receives 204 and crashes before committing its result. | Invoice saved. |
| T+30 s or later | The dispatcher can recover the due row. Worker B claims a new token and sends the same webhook ID. | The same invoice request arrives again. |
| After recovery | Only the current lease can commit an outcome. | A receiver that remembers the ID can return success without a second invoice. |

A stalled worker can also wake up late. The [worker's final update](../backend/delivery/src/main/java/com/eventrelay/delivery/Worker.java) requires both the event ID and its lease, then checks the affected row count. Once another claim replaces the lease, an old result updates zero rows and creates no outbox entry. Crossing a timestamp alone does not revoke the lease. The replacement changes the token.

There are three separate identities here.

| Identity | Lifetime | What it protects |
| --- | --- | --- |
| `Idempotency-Key` | One logical client submission | Prevents two MySQL events for the same request. |
| Dispatch token and worker lease | One claim at a time | Prevent stale records and workers from changing newer state. |
| `Webhook-Id` | Stable across retries and replay | Lets the receiver recognize a previously applied side effect. |

**What the test proves.** [The recovery check](../scripts/recovery.mjs) inserts the stored state left by an interrupted worker and waits for automatic delivery. It does not kill a live process or prove that a third-party receiver deduplicates invoices. That receiver must [verify the signature](operations.md#verify-incoming-webhooks) and commit its deduplication record together with its business change.

## The socket opened before the subscriber was ready

A local end-to-end check timed out after 45 seconds even though MySQL showed the event as delivered. An immediate rerun passed. That put the focus on the notification path.

The older test treated the browser's `open` event as permission to submit a webhook. The gateway can finish the client upgrade before the upstream session joins the notification service's set of subscribers. A fast delivery can pass through that gap. The timeout alone could not establish which frame was lost.

[The fix](https://github.com/AR-Ballava/EventRelay/commit/f3968c7) made the ordering explicit.

1. [Feed](../backend/notifications/src/main/java/com/eventrelay/notifications/Feed.java) registers the session and sends `{"ready":true}` under the same session lock used for broadcasts.
2. [The test client](../scripts/live.mjs) waits for that frame before submitting a uniquely named event.
3. It compares the incoming event ID with the ID returned by the API. Traffic from other clients cannot accidentally satisfy the test.

**What remains.** Readiness confirms registration. It cannot guarantee future delivery of every frame. The bounded fanout queue may drop updates and a disconnected client can miss them. The [React console](../frontend/src/Console.jsx) refreshes from HTTP after notifications and on a timer. Run `node scripts/live.mjs` to exercise the handshake.

## What would change at a different scale?

For one low-volume application, a MySQL queue and a background worker would be simpler to operate. In this project, Kafka gives analytics and live notifications separate consumption paths. MongoDB gives attempt records a separate expiry policy. The cost is more infrastructure, more failure modes and a delay between event state and history.

The next measurement worth adding is **time from acceptance to receiver acknowledgment under sustained load**. In the [two-scenario benchmark](performance.md), 1,568 events were still outstanding at the first post-test check. A fast 202 can coexist with a growing queue. Track oldest due work, delivery latency and consumer lag together before setting a throughput target for a deployment.
