package com.eventrelay.ingestion;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/events")
class Events {
    record Input(UUID endpointId, String type, JsonNode data) {}
    record Event(String id, String endpointId, String type, String status, int attempts, Instant createdAt) {}
    enum Status { PENDING, IN_FLIGHT, RETRY, DELIVERED, DEAD }
    private static final String FIELDS = "SELECT id,endpoint_id,event_type,status,attempts,created_at FROM events ";
    private static final RowMapper<Event> ROW = (rs, i) -> new Event(rs.getString("id"), rs.getString("endpoint_id"),
            rs.getString("event_type"), rs.getString("status"), rs.getInt("attempts"),
            rs.getTimestamp("created_at").toInstant());

    private final JdbcTemplate db;

    Events(JdbcTemplate db) { this.db = db; }

    @ExceptionHandler({CannotGetJdbcConnectionException.class, TransientDataAccessException.class})
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    void busy() { }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Event accept(@RequestHeader("Idempotency-Key") String key, @RequestBody Input input) {
        if (!key.matches("[a-zA-Z0-9._:-]{1,128}") || input.endpointId() == null || input.type() == null
                || !input.type().matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,99}")
                || input.data() == null || !input.data().isObject()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        String payload = input.data().toString();
        if (payload.getBytes(StandardCharsets.UTF_8).length > 65536)
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);

        String endpoint = input.endpointId().toString();
        String id = UUID.randomUUID().toString();
        Instant created = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        // A single autocommitted statement validates the destination and persists the job.
        // Only replays and invalid destinations pay for additional database round trips.
        try {
            int inserted = db.update("""
                    INSERT INTO events(id,request_key,endpoint_id,event_type,payload,created_at)
                    SELECT ?,?,id,?,?,? FROM endpoints WHERE id=? AND enabled=TRUE
                    """, id, key, input.type(), payload, java.sql.Timestamp.from(created), endpoint);
            if (inserted == 1) return new Event(id, endpoint, input.type(), "PENDING", 0, created);
        } catch (DuplicateKeyException existing) {
            // The unique request_key serializes competing submissions across replicas.
        }
        var previous = db.query("SELECT * FROM events WHERE request_key=?", (rs, i) -> {
            if (!endpoint.equals(rs.getString("endpoint_id")) || !input.type().equals(rs.getString("event_type"))
                    || !payload.equals(rs.getString("payload"))) throw new ResponseStatusException(HttpStatus.CONFLICT);
            return ROW.mapRow(rs, i);
        }, key);
        if (!previous.isEmpty()) return previous.getFirst();
        boolean found = db.queryForObject("SELECT EXISTS(SELECT 1 FROM endpoints WHERE id=?)", Boolean.class, endpoint);
        throw new ResponseStatusException(found ? HttpStatus.CONFLICT : HttpStatus.NOT_FOUND);
    }

    @GetMapping("/{id}")
    Event get(@PathVariable UUID id) {
        return db.query(FIELDS + "WHERE id=?", ROW, id.toString()).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @GetMapping
    List<Event> list(@RequestParam(required = false) Status status, @RequestParam(defaultValue = "0") int offset) {
        if (offset < 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        String order = "ORDER BY created_at DESC,id LIMIT 50 OFFSET ?";
        return status == null ? db.query(FIELDS + order, ROW, offset)
                : db.query(FIELDS + "WHERE status=? " + order, ROW, status.name(), offset);
    }

    @PostMapping("/{id}/replay")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void replay(@PathVariable UUID id) {
        int changed = db.update("""
                UPDATE events e JOIN endpoints t ON t.id=e.endpoint_id
                SET e.status='PENDING',e.next_at=NOW(6),e.retry_count=0
                WHERE e.id=? AND e.status='DEAD' AND t.enabled
                """, id.toString());
        if (changed == 0) throw new ResponseStatusException(HttpStatus.CONFLICT);
    }
}
