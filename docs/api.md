[EventRelay](../README.md) / API · [OpenAPI 3.0](openapi.yaml) · [Architecture](architecture.md) · [Operations](operations.md)

# HTTP API and webhook integration

The [OpenAPI contract](openapi.yaml) describes all ten HTTP operations. Import the file into an API client, select the local server and set its bearer token to the value of `RELAY_API_KEY`. The WebSocket handshake and signed outbound request are described separately below.

## First request

Start the [local stack](../README.md#quickstart). The API base URL is `http://localhost:8280/api`. The following terminal example works from the repository root on Windows, macOS and Linux.

```sh
node docs/examples/trace.mjs
```

The [example source](examples/trace.mjs) registers a synthetic endpoint, submits the same event eight times concurrently, checks that a conflicting submission returns 409 and polls until it observes a 503 followed by a 204. Each run writes a new endpoint and event. It uses only the local demo receiver and prints no keys.

## Authenticate

Use `Authorization: Bearer <RELAY_API_KEY>` for all HTTP requests. Use JSON and a known body length for writes. A regular JSON string passed to fetch or curl supplies the length. The gateway strips credentials before forwarding.

The examples below use Bash, curl and Node.js. Run the blocks in order in one shell from the repository root. They load only the API token from the generated file into a shell variable. For PowerShell, see [the equivalent flow](#powershell-example).

```bash
base=http://localhost:8280/api
token=$(sed -n 's/^RELAY_API_KEY=//p' .env | tr -d '\r')
auth="Authorization: Bearer $token"
curl -fsS -H "$auth" "$base/endpoints/targets"
```

### 1. Register a destination

```bash
endpoint=$(curl -fsS -H "$auth" -H 'Content-Type: application/json' \
  -d '{"name":"Billing sandbox","url":"http://receiver:8080/retry"}' \
  "$base/endpoints" | node -p "JSON.parse(require('node:fs').readFileSync(0, 'utf8')).endpoint.id")
```

A successful registration returns 201 with `endpoint` and `signingSecret`. This demo extracts only the ID and discards the secret. For a real receiver, save the secret securely at creation. The endpoint list never returns it. Names must contain 1–80 characters, include non-whitespace text and exclude control characters.

### 2. Submit an event

```bash
key=$(node -p "require('node:crypto').randomUUID()")
payload=$(printf '{"endpointId":"%s","type":"payment.created","data":{"amount":1250,"currency":"INR"}}' "$endpoint")
submit() {
  curl -fsS -H "$auth" -H "Idempotency-Key: $key" \
    -H 'Content-Type: application/json' -d "$payload" "$base/events"
}
event=$(submit | node -p "JSON.parse(require('node:fs').readFileSync(0, 'utf8')).id")
echo "$event"
submit
```

The second request returns the same ID. It may show a later status. A typical first **202 Accepted** body looks like this.

```json
{
  "id": "6d59559b-c52a-4154-b843-503c9fbe118d",
  "endpointId": "bca81588-06b8-4323-8ef2-e6ce98579f14",
  "type": "payment.created",
  "status": "PENDING",
  "attempts": 0,
  "createdAt": "2026-12-28T17:55:50.123456Z"
}
```

| Field | Rule |
| --- | --- |
| `Idempotency-Key` | Required. 1–128 ASCII letters, digits or `._:-`. Case-sensitive across the workspace. |
| `endpointId` | UUID of an enabled endpoint for a new submission. |
| `type` | 1–100 ASCII letters, digits or `._-`. Start with a letter or digit. |
| `data` | JSON object. Up to 65,536 UTF-8 bytes after serialization. The whole request body must fit 72 KiB. |

Keep the same key and payload if the client times out. The service compares the endpoint, type and serialized JSON object. Reordering fields can trigger a conflict. A key remains reserved while the MySQL row exists. To publish a distinct event, choose a fresh key.

### 3. Inspect the result

```bash
curl -fsS -H "$auth" "$base/events/$event"
curl -fsS -H "$auth" "$base/attempts?eventId=$event"
curl -fsS -H "$auth" "$base/summary"
```

Event status comes from MySQL. Attempt history arrives asynchronously from Kafka and is newest first. Repeat the reads after a few seconds. One successful event can contribute both a `RETRY` and a `DELIVERED` to the summary.

<p align="center"><img src="assets/retry.png" width="310" alt="Event details showing attempt one with HTTP 503 and attempt two with HTTP 204"></p>

### 4. Pause or replay

Pause an endpoint by sending `{"enabled":false}` to `PATCH /api/endpoints/{id}`. Resume with `true`. Pausing blocks new submissions. Work already claimed can finish. A queued event claimed while paused becomes dead.

For a replay demo, repeat registration and submission with the `/reject` destination. Wait for `DEAD`, then send the following request with that event's ID. The local receiver always returns 422, allowing you to inspect both terminal attempts.

```bash
curl -i -H "$auth" -H 'Content-Type: application/json' \
  -d '{}' "$base/events/$event/replay"
```

Replay returns 202 with an empty body. It keeps the event ID, original payload and lifetime attempt count. It resets the retry budget. A delivered or pending event, unknown ID or disabled endpoint returns 409.

## PowerShell example

Run in PowerShell 7 from the repository root. This creates a demo endpoint and discards its signing secret.

```powershell
$base = 'http://localhost:8280/api'
$keyLine = Get-Content .env | Where-Object { $_.StartsWith('RELAY_API_KEY=') }
$headers = @{ Authorization = 'Bearer ' + ($keyLine -split '=', 2)[1] }
$target = Invoke-RestMethod "$base/endpoints" -Method Post -Headers $headers -ContentType 'application/json' -Body '{"name":"Billing sandbox","url":"http://receiver:8080/retry"}'
$headers['Idempotency-Key'] = [guid]::NewGuid().ToString()
$body = @{ endpointId = $target.endpoint.id; type = 'payment.created'; data = @{ amount = 1250; currency = 'INR' } } | ConvertTo-Json
$event = Invoke-RestMethod "$base/events" -Method Post -Headers $headers -ContentType 'application/json' -Body $body
$event
Start-Sleep -Seconds 5
Invoke-RestMethod "$base/attempts?eventId=$($event.id)" -Headers $headers
```

## Route reference

Paths below are relative to `/api`. Offset is a nonnegative number of rows to skip. New writes can shift offsets between pages.

| Method | Path | Success |
| --- | --- | --- |
| GET | `/endpoints/targets` | 200 · exact allowed URLs |
| POST | `/endpoints` | 201 · registration and one-time secret |
| GET | `/endpoints?offset=0` | 200 · newest 100 endpoints per page |
| PATCH | `/endpoints/{id}` | 204 · enable or pause |
| POST | `/events` | 202 · persisted event or matching original |
| GET | `/events?status=DEAD&offset=0` | 200 · newest 50 events per page, optional status |
| GET | `/events/{id}` | 200 · current state |
| POST | `/events/{id}/replay` | 202 · dead event requeued |
| GET | `/attempts?eventId={id}` | 200 · latest 100 attempts, optional event ID |
| GET | `/summary` | 200 · retained counts per outcome, empty buckets omitted |

### Handling errors

| HTTP | Action |
| --- | --- |
| 400 / 415 | Check the JSON, required header, field formats and content type. |
| 401 | Check the workspace bearer token. The endpoint signing secret serves a different purpose. |
| 404 | Confirm the URL or ID. On a standalone static host, verify that `/api` reaches the gateway. |
| 409 | Check the original submission for a key conflict or the endpoint and event state for replay. |
| 411 / 413 | Send a fixed-length request or reduce the payload size. |
| 429 | Respect `Retry-After`. The Redis rate limit applies across the workspace. |
| 503 | Check Redis and database availability. Back off before retrying a submission with its original key. |

## WebSocket updates

Connect to `ws://localhost:8280/api/live` with the ordered protocols `relay` and `key.<RELAY_API_KEY>`. Only `relay` is negotiated. Treat the subprotocol header as sensitive. Use WSS in a TLS deployment. Wait for `{"ready":true}` before submitting an event to observe live. Subsequent frames contain [attempt objects](../backend/common/src/main/java/com/eventrelay/common/Attempt.java).

The gateway authenticates the upgrade. The notification service checks the configured browser origin and limits sessions per replica. Updates may be duplicated, dropped or reordered. Refetch history after reconnect. See [the tested Node client](../scripts/live.mjs) and [the React client](../frontend/src/Console.jsx).

## What the receiver gets

A worker sends an HTTP POST with `Content-Type: application/json`. Its JSON body contains `id`, `type` and `data`. The header `Webhook-Id` matches the event ID. `Webhook-Timestamp` contains Unix seconds. `Webhook-Signature` contains `v1=` followed by the hex HMAC-SHA256 of the ID, a period, timestamp, another period and the original body bytes.

Use the endpoint signing secret as UTF-8 text. [Verify the original bytes](operations.md#verify-incoming-webhooks) before parsing and record the webhook ID atomically with the business change. Return a 2xx response for a previously processed ID. The local demo receiver only checks that the headers are present.
