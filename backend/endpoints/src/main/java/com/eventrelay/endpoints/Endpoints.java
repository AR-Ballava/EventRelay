package com.eventrelay.endpoints;

import com.eventrelay.common.Signing;
import com.eventrelay.common.TargetPolicy;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/endpoints")
class Endpoints {
    record Create(String name, String url) {}
    record Endpoint(String id, String name, String url, boolean enabled) {}
    record Created(Endpoint endpoint, String signingSecret) {}
    record Toggle(Boolean enabled) {}

    private final JdbcTemplate db;
    private final Signing signing;
    private final TargetPolicy targets;

    Endpoints(JdbcTemplate db, @Value("${relay.master}") String key, @Value("${relay.targets}") String urls) {
        this.db = db;
        signing = new Signing(key);
        targets = new TargetPolicy(urls);
    }

    @GetMapping("/targets")
    List<String> targets() {
        return targets.urls().stream().sorted().toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Created create(@RequestBody Create input) {
        if (input.name() == null || !input.name().matches("[^\\p{Cntrl}]{1,80}")
                || input.name().isBlank() || !targets.allows(input.url())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        var endpoint = new Endpoint(UUID.randomUUID().toString(), input.name().strip(), input.url(), true);
        db.update("INSERT INTO endpoints (id,name,url) VALUES (?,?,?)", endpoint.id(), endpoint.name(), endpoint.url());
        return new Created(endpoint, signing.secret(endpoint.id()));
    }

    @GetMapping
    List<Endpoint> list(@RequestParam(defaultValue = "0") int offset) {
        if (offset < 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return db.query("SELECT * FROM endpoints ORDER BY created_at DESC,id LIMIT 100 OFFSET ?",
                (rs, n) -> new Endpoint(rs.getString("id"), rs.getString("name"),
                        rs.getString("url"), rs.getBoolean("enabled")), offset);
    }

    @PatchMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void toggle(@PathVariable UUID id, @RequestBody Toggle input) {
        if (input.enabled() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        if (db.update("UPDATE endpoints SET enabled=? WHERE id=?", input.enabled(), id.toString()) == 0)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
}
