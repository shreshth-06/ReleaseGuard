package com.releaseguard.worker.diagnostics;

import com.releaseguard.worker.messaging.EventContracts;
import com.releaseguard.worker.messaging.Topics;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.annotation.Profile;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Component
@Profile("local")
class PingListener {

    private static final Logger log = LoggerFactory.getLogger(PingListener.class);
    private final KafkaTemplate<String, String> kafka;
    private final EventContracts contracts;

    PingListener(KafkaTemplate<String, String> kafka, EventContracts contracts) {
        this.kafka = kafka;
        this.contracts = contracts;
    }

    @KafkaListener(topics = Topics.DIAGNOSTIC_PING_REQUESTED, groupId = "rg.browser-worker.diagnostics")
    void onPing(String message) throws Exception {
        var event = contracts.parse(Topics.DIAGNOSTIC_PING_REQUESTED, message);
        String correlationId = event.get("correlationId").asString();
        MDC.put("correlationId", correlationId);
        try {
            String pingId = event.at("/payload/pingId").asString();
            log.info("Ping {} received", pingId);
            String reply = contracts.build(Topics.DIAGNOSTIC_PING_COMPLETED, UUID.fromString(correlationId),
                    UUID.fromString(event.get("eventId").asString()),
                    UUID.fromString(event.get("workspaceId").asString()),
                    pingId + ":" + EventContracts.PRODUCER,
                    Map.of("pingId", pingId, "respondedBy", EventContracts.PRODUCER));
            kafka.send(Topics.DIAGNOSTIC_PING_COMPLETED, pingId, reply).get(6, TimeUnit.SECONDS);
        } finally {
            MDC.remove("correlationId");
        }
    }
}
