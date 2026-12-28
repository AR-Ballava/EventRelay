package com.eventrelay.delivery;

import com.eventrelay.common.Attempt;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@EnableScheduling
class Dispatcher {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final KafkaTemplate<String, String> kafka;

    Dispatcher(JdbcTemplate db, TransactionTemplate tx, KafkaTemplate<String, String> kafka) {
        this.db = db;
        this.tx = tx;
        this.kafka = kafka;
    }

    @Bean
    KafkaAdmin.NewTopics topics(@Value("${relay.replicas:1}") int replicas) {
        return new KafkaAdmin.NewTopics(TopicBuilder.name(Attempt.REQUESTS).partitions(12).replicas(replicas).build(),
                TopicBuilder.name(Attempt.OUTCOMES).partitions(6).replicas(replicas).build(),
                TopicBuilder.name(Attempt.DEAD).partitions(3).replicas(replicas).build());
    }

    record Message(String topic, String key, String body) {}

    // events is itself a durable queue. A lost send or worker crash leaves a due date.
    @Scheduled(fixedDelayString = "${relay.poll-ms:100}")
    void dispatch() throws Exception {
        var batch = tx.execute(ignored -> {
            var messages = db.query("""
                    SELECT id, IF(status='IN_FLIGHT' OR lease IS NULL,UUID(),lease)
                    FROM events WHERE next_at <= NOW(6)
                    ORDER BY next_at,id LIMIT 256 FOR UPDATE SKIP LOCKED
                    """, (rs, n) -> new Message(Attempt.REQUESTS, rs.getString(1), rs.getString(2)));
            if (!messages.isEmpty()) {
                db.batchUpdate("""
                        UPDATE events SET next_at=DATE_ADD(NOW(6),INTERVAL 60 SECOND),
                        status=IF(status='IN_FLIGHT','RETRY',status),lease=? WHERE id=?
                        """, messages, 256, (ps, m) -> {
                    ps.setString(1, m.body());
                    ps.setString(2, m.key());
                });
            }
            return messages;
        });
        publish(batch);
    }

    @Scheduled(fixedDelayString = "${relay.poll-ms:100}")
    void results() throws Exception {
        String claim = UUID.randomUUID().toString();
        var batch = tx.execute(ignored -> {
            var ids = db.queryForList("""
                    SELECT seq FROM outbox WHERE available_at <= NOW(6)
                    ORDER BY available_at,seq LIMIT 256 FOR UPDATE SKIP LOCKED
                    """, Long.class);
            if (ids.isEmpty()) return List.<Message>of();
            db.batchUpdate("""
                    UPDATE outbox SET claim=?,available_at=DATE_ADD(NOW(6),INTERVAL 60 SECOND) WHERE seq=?
                    """, ids, 256, (ps, id) -> {
                ps.setString(1, claim);
                ps.setLong(2, id);
            });
            return db.query("SELECT topic,event_id,message FROM outbox WHERE claim=? ORDER BY seq",
                    (rs, i) -> new Message(rs.getString(1), rs.getString(2), rs.getString(3)), claim);
        });
        if (!batch.isEmpty()) {
            publish(batch);
            db.update("DELETE FROM outbox WHERE claim=?", claim);
        }
    }

    private void publish(List<Message> messages) throws Exception {
        var pending = messages.stream().map(m -> kafka.send(m.topic(), m.key(), m.body()))
                .toArray(CompletableFuture[]::new);
        CompletableFuture.allOf(pending).get(20, TimeUnit.SECONDS);
    }
}
