package com.eventrelay.gateway;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

@Component
@Order(-100)
class Access implements WebFilter {
    private static final String PROTOCOL = "Sec-WebSocket-Protocol";
    private static final RedisScript<Long> BUCKET = RedisScript.of("""
            local now = redis.call('TIME')
            local ms = now[1]*1000 + math.floor(now[2]/1000)
            local rate = tonumber(ARGV[1])
            local prev = redis.call('HMGET',KEYS[1],'at','tokens')
            local tokens = math.min(rate, (tonumber(prev[2]) or rate)
              + math.max(0,ms-(tonumber(prev[1]) or ms))*rate/1000)
            if tokens < 1 then return 0 end
            redis.call('HSET',KEYS[1],'at',ms,'tokens',tokens-1)
            redis.call('EXPIRE',KEYS[1],5)
            return 1
            """, Long.class);

    private final ReactiveStringRedisTemplate redis;
    private final byte[] key;
    private final String rate;

    Access(ReactiveStringRedisTemplate redis, @Value("${relay.api-key}") String token,
           @Value("${relay.rate:400}") int rate) {
        if (!token.matches("[a-zA-Z0-9_-]{32,128}") || rate < 1) throw new IllegalArgumentException("Invalid API configuration");
        this.redis = redis;
        this.key = token.getBytes(StandardCharsets.UTF_8);
        this.rate = String.valueOf(rate);
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        var request = exchange.getRequest();
        String path = request.getURI().getRawPath();
        if (path.matches("/actuator/health(/readiness|/liveness)?")) return chain.filter(exchange);
        if (!path.matches("/api/[a-zA-Z0-9/-]+|/actuator/prometheus")) return reject(exchange, HttpStatus.NOT_FOUND);
        var headers = request.getHeaders();
        boolean live = path.equals("/api/live");
        String credential = headers.getFirst(live ? PROTOCOL : HttpHeaders.AUTHORIZATION);
        String prefix = live ? "relay, key." : "Bearer ";
        if (credential == null || !credential.startsWith(prefix) ||
                !MessageDigest.isEqual(key, credential.substring(prefix.length()).getBytes(StandardCharsets.UTF_8)))
            return reject(exchange, HttpStatus.UNAUTHORIZED);
        if (headers.getContentLength() > 73728) return reject(exchange, HttpStatus.PAYLOAD_TOO_LARGE);
        if (headers.containsHeader(HttpHeaders.TRANSFER_ENCODING) ||
                (headers.getContentLength() < 0 && !request.getMethod().matches("GET") && !live))
            return reject(exchange, HttpStatus.LENGTH_REQUIRED);

        var clean = request.mutate().headers(h -> {
            h.remove(HttpHeaders.AUTHORIZATION);
            h.remove(HttpHeaders.COOKIE);
            h.remove(PROTOCOL);
            if (live) h.set(PROTOCOL, "relay");
        }).build();
        exchange.getResponse().getHeaders().setCacheControl("no-store");
        return redis.execute(BUCKET, List.of("relay:api"), List.of(rate)).single()
                .timeout(Duration.ofSeconds(2)).onErrorReturn(-1L)
                .flatMap(result -> {
                    if (result < 0) return reject(exchange, HttpStatus.SERVICE_UNAVAILABLE);
                    if (result == 0) {
                        exchange.getResponse().getHeaders().set("Retry-After", "1");
                        return reject(exchange, HttpStatus.TOO_MANY_REQUESTS);
                    }
                    return chain.filter(exchange.mutate().request(clean).build());
                });
    }

    private Mono<Void> reject(ServerWebExchange exchange, HttpStatus status) {
        exchange.getResponse().setStatusCode(status);
        return exchange.getResponse().setComplete();
    }
}
