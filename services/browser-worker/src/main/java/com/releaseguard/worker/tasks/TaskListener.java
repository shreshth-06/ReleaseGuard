package com.releaseguard.worker.tasks;

import com.releaseguard.worker.messaging.EventContracts;
import com.releaseguard.worker.messaging.SignatureCheck;
import com.releaseguard.worker.messaging.Topics;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
class TaskListener {

    private static final Duration TOO_OLD = Duration.ofMinutes(9);
    private static final Logger log = LoggerFactory.getLogger(TaskListener.class);

    private final Set<String> done = Collections.newSetFromMap(new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > 10_000;
        }
    });
    private final KafkaTemplate<String, String> kafka;
    private final EventContracts contracts;
    private final WorkerTasks tasks;
    private final String workerId;

    private final SignatureCheck signature;

    TaskListener(KafkaTemplate<String, String> kafka, EventContracts contracts, WorkerTasks tasks, SignatureCheck signature) {
        this.signature = signature;
        this.kafka = kafka;
        this.contracts = contracts;
        this.tasks = tasks;
        this.workerId = "worker-" + UUID.randomUUID().toString().substring(0, 8);
    }

    @KafkaListener(topics = Topics.WORKER_TASK_REQUESTED, groupId = "rg.browser-worker.tasks", concurrency = "1")
    void onTask(String message) {
        JsonNode event = contracts.parse(Topics.WORKER_TASK_REQUESTED, message);
        signature.require(event);
        JsonNode payload = event.get("payload");
        MDC.put("correlationId", event.get("correlationId").asString());
        try {
            String what = payload.get("type").asString() + " " + payload.get("taskId").asString();
            if (Instant.parse(event.get("occurredAt").asString()).isBefore(Instant.now().minus(TOO_OLD))) {
                log.warn("{} skipped: too old", what);
                reply(event, new WorkerTasks.Part(1, 1, false, "TASK_EXPIRED", null, null));
                return;
            }
            if (done.contains(payload.get("taskId").asString())) {
                log.info("{} skipped: already done", what);
                return;
            }
            log.info("{} started", what);
            tasks.run(payload, part -> {
                reply(event, part);
                log.info("{} part {} of {}: {}", what, part.part(), part.partCount(), part.succeeded() ? "succeeded"
                        : "failed " + (part.route() == null ? part.diagnosticCode() : part.route().get("errorCode")));
            });
            // Shreshth :: Acknowledge only now, so a task whose answer was not sent is tried again.
            done.add(payload.get("taskId").asString());
        } finally {
            MDC.remove("correlationId");
        }
    }

    private void reply(JsonNode event, WorkerTasks.Part part) {
        String taskId = event.at("/payload/taskId").asString();
        Map<String, Object> payload = new HashMap<>(Map.of("taskId", taskId, "type", event.at("/payload/type").asString(),
                "status", part.succeeded() ? "SUCCEEDED" : "FAILED", "part", part.part(), "partCount", part.partCount(),
                "workerId", workerId));
        if (part.diagnosticCode() != null) {
            payload.put("diagnosticCode", part.diagnosticCode());
        }
        if (part.buildLabel() != null) {
            payload.put("buildLabel", part.buildLabel());
        }
        if (part.route() != null) {
            payload.put("route", part.route());
        }
        String reply = contracts.build(Topics.WORKER_TASK_COMPLETED, UUID.fromString(event.get("correlationId").asString()),
                UUID.fromString(event.get("eventId").asString()), UUID.fromString(event.get("workspaceId").asString()),
                taskId + ":" + part.part(), payload);
        try {
            kafka.send(Topics.WORKER_TASK_COMPLETED, taskId, reply).get(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Stopped before the result was sent", e);
        } catch (Exception e) {
            throw new IllegalStateException("The result could not be sent", e);
        }
    }
}
