package com.eventrelay.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import static org.junit.jupiter.api.Assertions.*;

class AccessTest {
    private final Access filter = new Access(null, "a".repeat(32), 1);

    @Test void protectsRoutesBeforeRedis() {
        for (var path : new String[]{"/api/events", "/api/live", "/actuator/prometheus"}) {
            var exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path));
            filter.filter(exchange, e -> fail()).block();
            assertEquals(HttpStatus.UNAUTHORIZED, exchange.getResponse().getStatusCode());
        }
    }

    @Test void boundsRequestsBeforeForwarding() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/api/events")
                .header("Authorization", "Bearer " + "a".repeat(32)).contentLength(80000));
        filter.filter(exchange, e -> fail()).block();
        assertEquals(HttpStatus.PAYLOAD_TOO_LARGE, exchange.getResponse().getStatusCode());
    }
}
