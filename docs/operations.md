[EventRelay](../README.md) / Operations · [Architecture](architecture.md) · [API](api.md) · [Development](development.md)

# Operating EventRelay

## Delivery guarantees

An insert into `events` is the commit point for HTTP 202. A unique binary request key arbitrates concurrent submissions. MySQL is authoritative. Kafka request records contain an event ID and dispatch token, with no payload or signing key. The consumer reads the payload only after claiming the matching SQL row.

* The dispatcher uses indexed due dates and `FOR UPDATE SKIP LOCKED` in batches of up to 256. Network I/O happens after commit. Missing sends are eligible again in 60 seconds. Requeued messages retain their dispatch token until claimed.
* A consumer atomically swaps the token for a 30-second worker lease. A stale or duplicate token cannot claim the row. A worker that loses its lease cannot overwrite another worker's outcome.
* HTTP connect timeout is two seconds and request timeout is five seconds. The client ignores response bodies and does not follow redirects. A 2xx ends delivery. Network errors, 408, 425, 429 and 5xx retry after 2, 4, 8 and 16 seconds plus up to 50% jitter. The fifth failure goes dead. Other responses fail permanently. Code 0 denotes a transport failure and -1 denotes a disabled or disallowed destination.
* Each delivery process has a circuit breaker per approved URL. At least ten calls and a 60% failure rate in the last twenty calls open the circuit for 15 seconds. Deferred jobs do not consume an attempt. Two half-open probes determine recovery.
* Outcome state and outbox rows commit together. Requests are manually acknowledged after processing. Results are deleted from the outbox only after Kafka acknowledgment. Failed sends are retried after the claim expires. Kafka topics are `relay.requests.v1`, `relay.attempts.v1` and `relay.dead.v1`. The last carries terminal failure metadata for investigation.
* Analytics upserts by event ID plus attempt number and manually acknowledges after MongoDB writes. Records expire after 30 days via a TTL index. WebSocket updates are best effort and can repeat, arrive out of order or be dropped under pressure. Reconcile with REST. A replay reuses the ID, preserves the cumulative attempt number and resets the retry budget.
* Pausing blocks new submissions. Already claimed HTTP requests can finish. A queued job reaching a paused endpoint becomes dead and requires explicit replay after resume.

**Delivery is at least once.** A worker can crash after a receiver commits and before the sender commits its result. Deduplicate by `Webhook-Id` at the receiver. An interrupted attempt might leave no attempt document. Separate events have no ordering guarantee.

## Verify incoming webhooks

Store the one-time signing secret in the receiver's secret store. Treat it as UTF-8 text, including its hex characters. Validate the original bytes before parsing. Here is an example for Node with lower-case request headers.

```js
import { createHmac, timingSafeEqual } from 'node:crypto'

export function valid(secret, headers, rawBuffer) {
  const id = headers['webhook-id']
  const timestamp = headers['webhook-timestamp']
  const signature = headers['webhook-signature']
  if (!id || !/^\d+$/.test(timestamp) ||
      Math.abs(Date.now() / 1000 - Number(timestamp)) > 300 ||
      !/^v1=[a-f0-9]{64}$/.test(signature)) return false
  const expected = createHmac('sha256', secret).update(id + '.' + timestamp + '.')
    .update(rawBuffer).digest()
  return timingSafeEqual(expected, Buffer.from(signature.slice(3), 'hex'))
}
```

Check that the authenticated JSON body ID matches the header. Atomically record the ID with the receiver's business change. Return a success response for an already processed ID. A retry has a new timestamp and signature. The local receiver only simulates statuses and header presence.

Keep the receiver's deduplication records for as long as a replay could repeat a business action. A manual replay retains the original webhook ID even days later. The five-minute timestamp check above limits the age of an individual signed request. It cannot replace business-level deduplication.

## Diagnosis

Run `docker compose ps -a`, then `docker compose logs --since 5m delivery ingestion`. The ownership initializer should exit with code zero. Check internal `/actuator/health` and `/actuator/prometheus` on each service. Gateway metrics require the API credential. Monitor HTTP errors, Hikari wait time, Kafka consumer lag, `relay_attempts_total`, `relay_circuit_deferred_total`, MySQL disk use and oldest due job. The attempt and circuit meters appear on first use.

```sql
SELECT status, COUNT(*), MIN(created_at) FROM events GROUP BY status;
SELECT MIN(next_at) FROM events WHERE next_at <= NOW(6);
SELECT COUNT(*), MIN(available_at) FROM outbox;
```

Run the SQL above in a read-only session against the `relay` database. The local stack also allows the following checks from the repository root.

```sh
docker compose exec -T delivery wget -qO- http://127.0.0.1:8080/actuator/health
docker compose exec -T kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server kafka:9092 --describe --group delivery-v1
docker compose exec -T kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server kafka:9092 --describe --group analytics-v1
docker compose exec -T kafka /opt/kafka/bin/kafka-get-offsets.sh --bootstrap-server kafka:9092 --topic relay.dead.v1
```

Compare lag across successive samples. Dead-topic offsets measure the log position, while the dashboard counts failure attempts. To find events that still need attention, filter the events view by **Dead letter**. Replaying an event leaves its original attempt in history.

If Kafka is unavailable, existing SQL jobs accumulate. Restore the broker, check the three topics and watch backlog drain before adding traffic. If history stops, compare event state with MongoDB health and analytics group lag. Retain Kafka records longer than the expected recovery window. A permanently malformed record requires operator intervention. Only replay dead events after investigating the cause.

## Before a public deployment

1. Keep backend ports private. The bundled network trusts its members. Terminate TLS, restrict browser origins, enforce network policies and service authentication, enable datastore authentication and TLS, and replace the local JDBC settings. Redact authorization, WebSocket subprotocol headers, signing keys, request bodies and URL paths in logs.
2. Replace demo targets with exact comma-separated HTTPS URLs in `RELAY_TARGETS`. Remove the demo receiver. Only trust controlled DNS names. Enforce egress filtering against private, loopback, link-local and metadata ranges, including IPv6 and DNS changes. See [OWASP's SSRF guidance](https://cheatsheetseries.owasp.org/cheatsheets/Server_Side_Request_Forgery_Prevention_Cheat_Sheet.html).
3. Use a secret manager. This build shares one workspace API key. Do not use it as a public multi-tenant control plane. Add per-tenant authorization, quotas and audit controls before serving untrusted tenants. Rotate the API key across replicas together. Changing `RELAY_MASTER` invalidates existing receiver keys, so coordinate re-registration before rotation.
4. Size and replicate the stores, configure broker replication and minimum in-sync replicas, and back up MySQL with its signing master. Rehearse restore and failover. Configure disk and queue alerts, encrypted storage, and an explicit SQL payload retention policy. SQL payloads and idempotency keys persist until removed. Deleting keys permits reuse.
5. Build immutable images in a trusted pipeline. Pin reviewed image digests, scan dependencies, set CPU and memory budgets and run sustained tests on the intended host. The small Compose JVM settings prioritize local footprint. Run migrations first and test rollback with compatible schema versions. The included CI verifies the stack and does not deploy it.
