package com.eventrelay.delivery;

import com.eventrelay.common.Signing;
import com.eventrelay.common.TargetPolicy;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class Sender {
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).version(HttpClient.Version.HTTP_1_1).build();
    private final Map<String, CircuitBreaker> breakers = new ConcurrentHashMap<>();
    private final CircuitBreakerConfig config = CircuitBreakerConfig.custom()
            .minimumNumberOfCalls(10).slidingWindowSize(20).failureRateThreshold(60)
            .waitDurationInOpenState(Duration.ofSeconds(15)).permittedNumberOfCallsInHalfOpenState(2).build();
    private final TargetPolicy policy;
    private final Signing signing;

    Sender(@Value("${relay.master}") String master, @Value("${relay.targets}") String urls) {
        policy = new TargetPolicy(urls);
        signing = new Signing(master);
    }

    int send(Worker.Job job, String body) throws InterruptedException {
        if (!job.enabled() || !policy.allows(job.url())) return -1;
        var breaker = breakers.computeIfAbsent(job.url(), url -> CircuitBreaker.of(url, config));
        if (!breaker.tryAcquirePermission()) return -2;
        long start = System.nanoTime();
        long time = Instant.now().getEpochSecond();
        var request = HttpRequest.newBuilder(URI.create(job.url())).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .header("Webhook-Id", job.id())
                .header("Webhook-Timestamp", String.valueOf(time))
                .header("Webhook-Signature", signing.signature(job.endpointId(), job.id(), time, body))
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        try {
            // Do not buffer an untrusted response or wait for a slow response body.
            var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (var ignored = response.body()) {
                int code = response.statusCode();
                long elapsed = System.nanoTime() - start;
                if (RetryPolicy.transientFailure(code))
                    breaker.onError(elapsed, TimeUnit.NANOSECONDS, new IOException("Transient HTTP status " + code));
                else breaker.onSuccess(elapsed, TimeUnit.NANOSECONDS);
                return code;
            }
        } catch (IOException ex) {
            breaker.onError(System.nanoTime() - start, TimeUnit.NANOSECONDS, ex);
            return 0;
        } catch (InterruptedException ex) {
            breaker.releasePermission();
            throw ex;
        }
    }
}
