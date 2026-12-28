package com.eventrelay.notifications;

import com.eventrelay.common.Attempt;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.config.annotation.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Component
@EnableWebSocket
class Feed extends TextWebSocketHandler implements WebSocketConfigurer, SubProtocolCapable {
    private final Set<WebSocketSession> sessions = ConcurrentHashMap.newKeySet();
    private final String origin;
    // A slow browser must never block a Kafka consumer. Clients also refresh over HTTP.
    private final ExecutorService fanout = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(256), new ThreadPoolExecutor.DiscardOldestPolicy());

    Feed(@Value("${relay.origin}") String origin) {
        this.origin = origin;
    }

    @Override public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(this, "/api/live").setAllowedOrigins(origin);
    }

    @Override public List<String> getSubProtocols() { return List.of("relay"); }

    @Override public void afterConnectionEstablished(WebSocketSession session) throws IOException {
        if (sessions.size() >= 500) {
            session.close(CloseStatus.SERVICE_OVERLOAD);
            return;
        }
        // The gateway can finish the client upgrade before this upstream socket exists.
        // Signal readiness only after registering, serialized with broadcasts.
        synchronized (session) {
            sessions.add(session);
            session.sendMessage(new TextMessage("{\"ready\":true}"));
        }
    }

    @Override public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessions.remove(session);
    }

    @KafkaListener(topics = Attempt.OUTCOMES, groupId = "feed-${random.uuid}",
            properties = "auto.offset.reset=latest", concurrency = "1")
    void broadcast(String payload, Acknowledgment ack) {
        if (!sessions.isEmpty()) fanout.execute(() -> sessions.forEach(session -> {
            try {
                synchronized (session) {
                    session.sendMessage(new TextMessage(payload));
                }
            } catch (IOException | IllegalStateException ex) {
                sessions.remove(session);
                try { session.close(); } catch (IOException ignored) { }
            }
        }));
        ack.acknowledge();
    }

    @PreDestroy void stop() { fanout.shutdownNow(); }
}
