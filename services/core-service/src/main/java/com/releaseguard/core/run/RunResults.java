package com.releaseguard.core.run;

import com.releaseguard.core.common.CorrelationIdFilter;
import com.releaseguard.core.messaging.EventContracts;
import com.releaseguard.core.messaging.Topics;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class RunResults {

    private final RunTracker tracker;
    private final EventContracts contracts;

    RunResults(RunTracker tracker, EventContracts contracts) {
        this.tracker = tracker;
        this.contracts = contracts;
    }

    @KafkaListener(topics = {Topics.EXECUTION_RUN_PROGRESSED, Topics.EXECUTION_TEST_COMPLETED, Topics.EXECUTION_RUN_COMPLETED},
            groupId = "${releaseguard.consumer-group}.execution")
    void onResult(ConsumerRecord<String, String> message) {
        var event = contracts.parse(message.topic(), message.value());
        MDC.put(CorrelationIdFilter.KEY, event.get("correlationId").asString());
        try {
            tracker.received(message.topic(), event);
        } finally {
            MDC.remove(CorrelationIdFilter.KEY);
        }
    }

    // Shreshth :: Waits after a start, so heartbeats that arrived meanwhile are read before a Worker is called lost.
    @Scheduled(initialDelayString = "${releaseguard.lease-check-delay:PT75S}", fixedDelayString = "PT5S")
    void endOverdue() {
        tracker.endOverdue();
    }
}
