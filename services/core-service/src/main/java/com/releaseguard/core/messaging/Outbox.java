package com.releaseguard.core.messaging;

import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.common.CorrelationIdFilter;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class Outbox {

    private static final Logger log = LoggerFactory.getLogger(Outbox.class);
    private final JdbcClient jdbc;
    private final EventContracts contracts;
    private final KafkaTemplate<String, String> kafka;

    private final MessageSigner signer;

    Outbox(JdbcClient jdbc, EventContracts contracts, KafkaTemplate<String, String> kafka, MessageSigner signer, MeterRegistry metrics) {
        this.signer = signer;
        metrics.gauge("rg.outbox.pending.events", this, Outbox::waiting);
        this.jdbc = jdbc;
        this.contracts = contracts;
        this.kafka = kafka;
    }

    private double waiting() {
        return jdbc.sql("SELECT count(*) FROM outbox_events WHERE published_at IS NULL").query(Long.class).single();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public int add(CurrentUser user, String topic, String aggregate, UUID id, Map<String, Object> payload) {
        return save(user, topic, aggregate, id, id.toString(), payload, signer::sign);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void addUnsigned(CurrentUser user, String topic, String aggregate, UUID id, String idempotencyKey, Map<String, Object> payload) {
        save(user, topic, aggregate, id, idempotencyKey, payload, UnaryOperator.identity());
    }

    private int save(CurrentUser user, String topic, String aggregate, UUID id, String idempotencyKey, Map<String, Object> payload, UnaryOperator<Map<String, Object>> finish) {
        UUID correlation = UUID.fromString(MDC.get(CorrelationIdFilter.KEY));
        String event = contracts.build(topic, correlation, null, user.workspaceId(), idempotencyKey, payload, finish);
        jdbc.sql("""
                INSERT INTO outbox_events (id, aggregate_type, aggregate_id, topic, message_key, payload, correlation_id)
                VALUES (?, ?, ?, ?, ?, ?::jsonb, ?)""")
                .params(UUID.randomUUID(), aggregate, id, topic, id.toString(), event, correlation).update();
        return event.getBytes(StandardCharsets.UTF_8).length;
    }

    private record Waiting(UUID id, String topic, String messageKey, String payload) {
    }

    @Scheduled(fixedDelayString = "PT0.5S")
    @Transactional
    public void send() {
        var waiting = jdbc.sql("""
                SELECT id, topic, message_key, payload FROM outbox_events WHERE published_at IS NULL
                ORDER BY created_at LIMIT 20 FOR UPDATE SKIP LOCKED""").query(Waiting.class).list();
        for (Waiting event : waiting) {
            try {
                kafka.send(event.topic(), event.messageKey(), event.payload()).get(6, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                jdbc.sql("UPDATE outbox_events SET retry_count = retry_count + 1 WHERE id = ?").param(event.id()).update();
                log.warn("Kafka did not accept an event for {}. It stays in the outbox: {}", event.topic(), e.getClass().getSimpleName());
                return;
            }
            jdbc.sql("UPDATE outbox_events SET published_at = now() WHERE id = ?").param(event.id()).update();
        }
    }
}
