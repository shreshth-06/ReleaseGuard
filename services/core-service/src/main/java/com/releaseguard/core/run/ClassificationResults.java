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
class ClassificationResults {

    private final Classifications classifications;
    private final EventContracts contracts;

    ClassificationResults(Classifications classifications, EventContracts contracts) {
        this.classifications = classifications;
        this.contracts = contracts;
    }

    @KafkaListener(topics = Topics.FAILURE_CLASSIFICATION_COMPLETED, groupId = "${releaseguard.consumer-group}.classification")
    void onAnswer(ConsumerRecord<String, String> message) {
        var event = contracts.parse(message.topic(), message.value());
        MDC.put(CorrelationIdFilter.KEY, event.get("correlationId").asString());
        try {
            classifications.received(event);
        } finally {
            MDC.remove(CorrelationIdFilter.KEY);
        }
    }

    @Scheduled(initialDelayString = "${releaseguard.classification-check-delay:PT30S}", fixedDelayString = "${releaseguard.classification-check-delay:PT30S}")
    void endOverdue() {
        classifications.endOverdue();
    }
}
