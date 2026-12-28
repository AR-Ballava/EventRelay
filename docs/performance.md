[EventRelay](../README.md) / Performance · [Test strategy](development.md#test-strategy) · [Load script](../tests/load.js)

# Measured performance

## What the tests measure

The k6 container posts a small JSON event with a distinct idempotency key through Nginx, Spring Cloud Gateway, Redis and ingestion. A 202 follows durable MySQL acceptance. The latency metric is k6 `http_req_duration{route:events}`, excluding endpoint setup. The rest of the stack runs concurrently and delivers over HTTP to an internal receiver. A separate SQL count checks eventual delivery. These numbers do not measure internet latency or webhook end-to-end p95.

### GitHub Actions

A fresh Ubuntu hosted runner ran all services and k6 on the same machine. [The first benchmark](https://github.com/AR-Ballava/EventRelay/actions/runs/52354031138/job/161928737108) at `a8fe55c` accepted all 7,501 events in a 30-second constant-arrival test at 250 events/s. API p95 was 33.68 ms, with zero dropped iterations or failed HTTP requests. The first post-test query counted 7,501 delivered events. The 100 preallocated virtual users were a capacity limit for this open model.

[The follow-up run](https://github.com/AR-Ballava/EventRelay/actions/runs/52354787814/job/161931327854) at `f3968c7` ran two scenarios sequentially against another fresh stack. Each had a 30-second measurement window. The second scenario started with a warm application.

| Scenario | HTTP 202 | Event API p95 | Failed HTTP requests | k6 overall iterations/s |
| --- | ---: | ---: | ---: | ---: |
| Constant arrival at 250/s, 100 VUs available | 7,500 / 7,500 | 178.29 ms | 0 | 249.83 |
| 100 active VUs, one request per user every 400 ms | 7,501 / 7,501 | 23.13 ms | 0 | 246.65 |

The first scenario dropped zero iterations. The second kept 100 VUs active throughout, staggering initial requests over 400 ms. The k6 overall rate includes the final pacing waits. Active virtual users can be waiting for their next scheduled request. This test did not keep 100 HTTP requests in flight simultaneously.

The first SQL check after both runs counted 13,433 of 15,001 events delivered. Subsequent checks at five-second intervals counted 14,800 and 15,001. The queue drained after the request window. These results support a short ingestion benchmark and do not establish sustained 250/s delivery capacity.

### Local results and limits

The Windows Docker Desktop environment allocated 3.45 GiB to Docker, shared with another application. The host was under memory pressure. Local performance was substantially lower. The scenarios below changed between runs and should not be compared as a controlled experiment.

| Scenario | Accepted / attempted | Event API p95 | Dropped iterations |
| --- | ---: | ---: | ---: |
| Original SQL path, full stack, target 250/s for 30 s | 532 / 759 | 10.53 s | 6,664 |
| One-statement acceptance, workers paused, target 250/s for 10 s | 680 / 704 | 6.61 s | 1,846 |
| One-statement acceptance, full stack, target 5/s for 15 s | 84 / 85 | 4.97 s | 0 |

The initial run exhausted database connections. Log inspection showed Hikari wait timeouts. The updated path uses a single conditional insert and returns 503 for transient database pressure. The local host still missed the performance thresholds. With a further 21 warm-up requests, all 1,317 accepted load events eventually reached DELIVERED. These are short, environment-specific tests. Establish capacity separately for the intended deployment, payload sizes, downstream latency and failure mix.

## Reproduce

Start a clean local stack with the demo destinations and run from the repository root.

```sh
docker compose run --rm -T k6
docker compose run --rm -T k6 run -e MODE=paced /load.js
```

Override `RATE` or `DURATION` for exploratory runs. Use the workflow's manual trigger to run both tests in isolation. The workflow also runs them when a push head commit message includes `[benchmark]`. The thresholds require every request to succeed, every event to return 202 and API p95 below 200 ms. Open-model runs also require zero dropped iterations. For the paced model inspect the actual number of iterations because slow responses can reduce the achieved rate. The workflow compares the persisted and delivered counts for the two scenarios combined, allowing up to two minutes for draining.
