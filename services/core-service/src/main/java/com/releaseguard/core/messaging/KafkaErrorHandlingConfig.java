package com.releaseguard.core.messaging;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Headers;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.util.backoff.ExponentialBackOff;

@Configuration
class KafkaErrorHandlingConfig {

    private static final Pattern CORRELATION_ID =
            Pattern.compile("\"correlationId\"\\s*:\\s*\"([0-9a-fA-F-]{36})\"");

    @Bean
    CommonErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template) {
        var recoverer = new DeadLetterPublishingRecoverer(template,
                (record, exception) -> new TopicPartition(Topics.dlqFor(record.topic()), -1));
        recoverer.setFailIfSendResultIsError(true);
        recoverer.excludeHeader(DeadLetterPublishingRecoverer.HeaderNames.HeadersToAdd.values());
        recoverer.setHeadersFunction(KafkaErrorHandlingConfig::headers);
        var backOff = new ExponentialBackOff(1_000, 5);
        backOff.setJitter(200);
        backOff.setMaxAttempts(3);
        var handler = new DefaultErrorHandler(recoverer, backOff);
        handler.addNotRetryableExceptions(ContractViolationException.class);
        return handler;
    }

    private static Headers headers(ConsumerRecord<?, ?> record, Exception exception) {
        boolean contract = false;
        String group = "";
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            contract |= cause instanceof ContractViolationException;
            if (cause instanceof ListenerExecutionFailedException failed && failed.getGroupId() != null) {
                group = failed.getGroupId();
            }
        }
        var headers = new RecordHeaders();
        add(headers, "rg-source-topic", record.topic());
        add(headers, "rg-source-partition", String.valueOf(record.partition()));
        add(headers, "rg-source-offset", String.valueOf(record.offset()));
        add(headers, "rg-consumer-group", group);
        add(headers, "rg-error-code", contract ? "CONTRACT_VIOLATION" : "RETRIES_EXHAUSTED");
        var correlation = CORRELATION_ID.matcher(String.valueOf(record.value()));
        add(headers, "rg-correlation-id", correlation.find() ? correlation.group(1) : "");
        return headers;
    }

    private static void add(Headers headers, String name, String value) {
        headers.add(name, value.getBytes(StandardCharsets.UTF_8));
    }
}
