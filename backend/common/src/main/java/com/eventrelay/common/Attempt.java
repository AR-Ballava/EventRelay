package com.eventrelay.common;

import java.time.Instant;

public record Attempt(String id, String eventId, String endpointId, String type, int number,
                      String status, int httpCode, long durationMs, Instant occurredAt) {
    public static final String REQUESTS = "relay.requests.v1";
    public static final String OUTCOMES = "relay.attempts.v1";
    public static final String DEAD = "relay.dead.v1";
}
