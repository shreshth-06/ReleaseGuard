package com.releaseguard.core.discovery;

import com.releaseguard.core.common.CorrelationIdFilter;
import com.releaseguard.core.messaging.EventContracts;
import com.releaseguard.core.messaging.Topics;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class WorkerResults {

    private final DiscoveryService service;
    private final EventContracts contracts;

    WorkerResults(DiscoveryService service, EventContracts contracts) {
        this.service = service;
        this.contracts = contracts;
    }

    @KafkaListener(topics = Topics.WORKER_TASK_COMPLETED, groupId = "${releaseguard.consumer-group}.worker-tasks")
    void onResult(String message) {
        var event = contracts.parse(Topics.WORKER_TASK_COMPLETED, message);
        MDC.put(CorrelationIdFilter.KEY, event.get("correlationId").asString());
        try {
            service.received(UUID.fromString(event.get("workspaceId").asString()), event.get("payload"));
        } finally {
            MDC.remove(CorrelationIdFilter.KEY);
        }
    }

    @Scheduled(fixedDelayString = "PT15S")
    void endOverdue() {
        service.endOverdue();
    }
}
