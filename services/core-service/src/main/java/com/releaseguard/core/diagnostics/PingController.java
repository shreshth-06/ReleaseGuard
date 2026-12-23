package com.releaseguard.core.diagnostics;

import com.releaseguard.core.common.CorrelationIdFilter;
import com.releaseguard.core.messaging.EventContracts;
import com.releaseguard.core.messaging.Topics;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("local")
@RequestMapping("/internal/diagnostics/pings")
class PingController {

    private static final Logger log = LoggerFactory.getLogger(PingController.class);
    private static final UUID NO_WORKSPACE = new UUID(0, 0);
    private static final int MAX_PINGS = 100;

    private final KafkaTemplate<String, String> kafka;
    private final EventContracts contracts;
    private final Map<String, Set<String>> replies = new ConcurrentHashMap<>();

    PingController(KafkaTemplate<String, String> kafka, EventContracts contracts) {
        this.kafka = kafka;
        this.contracts = contracts;
    }

    record Ping(String pingId, Set<String> replies) {
    }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    Ping send(@RequestAttribute(CorrelationIdFilter.KEY) String correlationId) throws Exception {
        if (replies.size() >= MAX_PINGS) {
            replies.clear();
        }
        String pingId = UUID.randomUUID().toString();
        String event = contracts.build(Topics.DIAGNOSTIC_PING_REQUESTED, UUID.fromString(correlationId), null,
                NO_WORKSPACE, pingId, Map.of("pingId", pingId, "message", "connectivity check"));
        replies.put(pingId, ConcurrentHashMap.newKeySet());
        kafka.send(Topics.DIAGNOSTIC_PING_REQUESTED, pingId, event).get(6, TimeUnit.SECONDS);
        log.info("Ping {} sent", pingId);
        return new Ping(pingId, Set.of());
    }

    @GetMapping("/{pingId}")
    Ping status(@PathVariable UUID pingId) {
        return new Ping(pingId.toString(), replies.getOrDefault(pingId.toString(), Set.of()));
    }

    @KafkaListener(topics = Topics.DIAGNOSTIC_PING_COMPLETED, groupId = "${releaseguard.consumer-group}.diagnostics")
    void onReply(String message) {
        var event = contracts.parse(Topics.DIAGNOSTIC_PING_COMPLETED, message);
        org.slf4j.MDC.put(CorrelationIdFilter.KEY, event.get("correlationId").asString());
        try {
            String responder = event.at("/payload/respondedBy").asString();
            replies.computeIfPresent(event.at("/payload/pingId").asString(), (id, seen) -> {
                seen.add(responder);
                return seen;
            });
            log.info("Ping reply from {}", responder);
        } finally {
            org.slf4j.MDC.remove(CorrelationIdFilter.KEY);
        }
    }
}
