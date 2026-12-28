package com.eventrelay.analytics;

import com.eventrelay.common.Attempt;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.annotation.Bean;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.util.backoff.FixedBackOff;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

@RestController
class History {
    private final MongoTemplate mongo;
    private final ObjectMapper mapper;

    History(MongoTemplate mongo, ObjectMapper mapper) {
        this.mongo = mongo;
        this.mapper = mapper;
        var indexes = mongo.indexOps(Attempt.class);
        indexes.createIndex(new Index().on("occurredAt", Sort.Direction.DESC).expire(Duration.ofDays(30)));
        indexes.createIndex(new Index().on("eventId", Sort.Direction.ASC).on("occurredAt", Sort.Direction.DESC));
        indexes.createIndex(new Index().on("status", Sort.Direction.ASC));
    }

    @Bean
    DefaultErrorHandler retryStorageFailure() {
        return new DefaultErrorHandler(new FixedBackOff(2000, FixedBackOff.UNLIMITED_ATTEMPTS));
    }

    @KafkaListener(topics = Attempt.OUTCOMES, groupId = "analytics-v1")
    void persist(String message, Acknowledgment ack) {
        // Attempt.id maps to Mongo _id, so duplicates replace the same document.
        mongo.save(mapper.readValue(message, Attempt.class));
        ack.acknowledge();
    }

    @GetMapping("/api/attempts")
    List<Attempt> recent(@RequestParam(required = false) UUID eventId) {
        var query = new Query();
        if (eventId != null) query.addCriteria(Criteria.where("eventId").is(eventId.toString()));
        return mongo.find(query.with(Sort.by(Sort.Direction.DESC, "occurredAt", "_id")).limit(100), Attempt.class);
    }

    record Count(String id, long count) {}

    @GetMapping("/api/summary")
    Map<String, Long> summary() {
        var pipeline = Aggregation.newAggregation(Aggregation.group("status").count().as("count"));
        return mongo.aggregate(pipeline, Attempt.class, Count.class).getMappedResults()
                .stream().collect(Collectors.toMap(Count::id, Count::count));
    }
}
