package com.eventrelay.delivery;

import com.eventrelay.common.Attempt;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Component
class Worker {
    record Job(String id, String endpointId, String type, String data, String url,
               boolean enabled, int attempts, int failures) {}

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;
    private final Sender sender;
    private final MeterRegistry metrics;

    Worker(JdbcTemplate db, TransactionTemplate tx, ObjectMapper mapper, Sender sender, MeterRegistry metrics) {
        this.db = db;
        this.tx = tx;
        this.mapper = mapper;
        this.sender = sender;
        this.metrics = metrics;
    }

    @KafkaListener(topics = Attempt.REQUESTS, groupId = "delivery-v1")
    void receive(ConsumerRecord<String, String> request, Acknowledgment ack) throws InterruptedException {
        String lease = UUID.randomUUID().toString();
        Job job = tx.execute(ignored -> claim(request.key(), request.value(), lease));
        if (job != null) {
            String body = mapper.writeValueAsString(Map.of("id", job.id(), "type", job.type(),
                    "data", mapper.readTree(job.data())));
            long start = System.nanoTime();
            int code = sender.send(job, body);
            long ms = (System.nanoTime() - start) / 1_000_000;
            if (code == -2) {
                db.update("""
                        UPDATE events SET status='RETRY',lease=NULL,next_at=DATE_ADD(NOW(6),INTERVAL 15 SECOND)
                        WHERE id=? AND lease=?
                        """, job.id(), lease);
                metrics.counter("relay.circuit.deferred").increment();
            } else {
                tx.executeWithoutResult(ignored -> finish(job, lease, code, ms));
            }
        }
        ack.acknowledge();
    }

    private Job claim(String id, String dispatchToken, String lease) {
        int claimed = db.update("""
                UPDATE events SET status='IN_FLIGHT',lease=?,next_at=DATE_ADD(NOW(6),INTERVAL 30 SECOND)
                WHERE id=? AND lease=? AND status IN ('PENDING','RETRY')
                """, lease, id, dispatchToken);
        if (claimed == 0) return null;
        return db.queryForObject("""
                SELECT e.*,t.url,t.enabled FROM events e JOIN endpoints t ON e.endpoint_id=t.id WHERE e.id=?
                """, (rs, i) -> new Job(id, rs.getString("endpoint_id"), rs.getString("event_type"),
                rs.getString("payload"), rs.getString("url"), rs.getBoolean("enabled"),
                rs.getInt("attempts"), rs.getInt("retry_count")), id);
    }

    private void finish(Job job, String lease, int code, long elapsed) {
        String status = RetryPolicy.status(code, job.failures());
        int count = job.attempts() + 1;
        int updated = db.update("""
                UPDATE events SET status=?,attempts=?,retry_count=retry_count+1,lease=NULL,
                next_at=IF(?='RETRY',DATE_ADD(NOW(6), INTERVAL ? SECOND),NULL)
                WHERE id=? AND lease=?
                """, status, count, status, RetryPolicy.delay(job.failures()), job.id(), lease);
        if (updated == 0) return; // an expired worker cannot overwrite a later claim
        String json = mapper.writeValueAsString(new Attempt(job.id() + ":" + count, job.id(), job.endpointId(),
                job.type(), count, status, code, elapsed, Instant.now()));
        enqueue(Attempt.OUTCOMES, job.id(), json);
        if ("DEAD".equals(status)) enqueue(Attempt.DEAD, job.id(), json);
        metrics.counter("relay.attempts", "status", status).increment();
    }

    private void enqueue(String topic, String id, String json) {
        db.update("INSERT INTO outbox(topic,event_id,message) VALUES (?,?,?)", topic, id, json);
    }
}
