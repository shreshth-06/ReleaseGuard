package com.releaseguard.worker.runs;

import com.releaseguard.worker.browser.CaseRunner;
import com.releaseguard.worker.messaging.ContractViolationException;
import com.releaseguard.worker.messaging.EventContracts;
import com.releaseguard.worker.messaging.SignatureCheck;
import com.releaseguard.worker.messaging.Topics;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.event.EventListener;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.event.ListenerContainerIdleEvent;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
class RunListener {

    private static final Logger log = LoggerFactory.getLogger(RunListener.class);
    private static final String RUNS = "runs";
    private static final String CANCELLATIONS = "cancellations";
    private static final Duration TOO_OLD = Duration.ofHours(24);
    private static final Duration HEARTBEAT = Duration.ofSeconds(10);

    private record Going(String executionId, RunExecutor.Stop stop) {
    }

    private final KafkaTemplate<String, String> kafka;
    private final EventContracts contracts;
    private final SignatureCheck signature;
    private final RunExecutor executor;
    private final KafkaListenerEndpointRegistry containers;
    private final String workerId = "worker-" + UUID.randomUUID().toString().substring(0, 8);
    private final String version;
    private final ExecutorService browserThread = Executors.newSingleThreadExecutor(r -> new Thread(r, "test-run"));
    private final ScheduledExecutorService heartbeats = Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "heartbeat"));
    private final Set<String> cancelled = ConcurrentHashMap.newKeySet();
    private final Set<String> seen = Collections.newSetFromMap(Collections.synchronizedMap(new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > 10_000;
        }
    }));
    private volatile Going going;
    private volatile boolean stopping;

    RunListener(KafkaTemplate<String, String> kafka, EventContracts contracts, SignatureCheck signature, RunExecutor executor, KafkaListenerEndpointRegistry containers,
                @org.springframework.beans.factory.annotation.Value("${releaseguard.version:0.1.0}") String version) {
        this.kafka = kafka;
        this.contracts = contracts;
        this.signature = signature;
        this.executor = executor;
        this.containers = containers;
        this.version = version;
    }

    @KafkaListener(id = CANCELLATIONS, topics = Topics.EXECUTION_CANCELLATION_REQUESTED, groupId = "rg.browser-worker.cancellations.#{T(java.util.UUID).randomUUID().toString()}",
            containerPostProcessor = "idleEvents")
    void onCancellation(String message) {
        JsonNode event = contracts.parse(Topics.EXECUTION_CANCELLATION_REQUESTED, message);
        signature.require(event);
        String execution = event.at("/payload/executionId").asString();
        cancelled.add(execution);
        Going now = going;
        if (now != null && now.executionId().equals(execution)) {
            log.info("The run is being cancelled");
            now.stop().now("CANCELLED");
        }
    }

    @EventListener
    void cancellationsRead(ListenerContainerIdleEvent event) {
        var runs = containers.getListenerContainer(RUNS);
        if (event.getListenerId().startsWith(CANCELLATIONS) && event.getTopicPartitions() != null && !event.getTopicPartitions().isEmpty() && runs != null && !runs.isRunning() && !stopping) {
            runs.start();
            log.info("Ready for test runs");
        }
    }

    @KafkaListener(id = RUNS, topics = Topics.EXECUTION_RUN_REQUESTED, groupId = "rg.browser-worker.execution", autoStartup = "false", ackMode = "MANUAL_IMMEDIATE", concurrency = "1")
    void onRun(String message, Acknowledgment read) {
        JsonNode event = contracts.parse(Topics.EXECUTION_RUN_REQUESTED, message);
        signature.require(event);
        JsonNode payload = event.get("payload");
        for (JsonNode test : payload.get("testCases")) {
            if (!SignatureCheck.hash(test.get("plan")).equals(test.get("contentHash").asString())) {
                throw new ContractViolationException("PLAN_CHANGED", "A plan differs from the approved one");
            }
        }
        String execution = payload.get("executionId").asString();
        String run = payload.get("runId").asString();
        read.acknowledge();
        if (!seen.add(execution) || cancelled.contains(execution)) {
            log.info("Run {} skipped: already seen or cancelled", run);
            return;
        }
        if (Instant.parse(event.get("occurredAt").asString()).isBefore(Instant.now().minus(TOO_OLD))) {
            log.warn("Run {} skipped: too old", run);
            var late = new Report(event);
            late.started();
            late.completed("ERROR", Instant.now(), Map.of("passed", 0, "failed", 0, "error", 0, "skipped", payload.get("testCases").size(), "timedOut", 0, "cancelled", 0), 0, "RUN_EXPIRED", null);
            return;
        }
        var container = containers.getListenerContainer(RUNS);
        container.pause();
        var current = new Going(execution, new RunExecutor.Stop());
        going = current;
        if (cancelled.contains(execution)) {
            current.stop().now("CANCELLED");
        }
        browserThread.submit(() -> {
            MDC.put("correlationId", event.get("correlationId").asString());
            var report = new Report(event);
            var beat = heartbeats.scheduleAtFixedRate(report::heartbeat, HEARTBEAT.toSeconds(), HEARTBEAT.toSeconds(), TimeUnit.SECONDS);
            try {
                log.info("Run {} started with {} tests", run, payload.get("testCases").size());
                executor.execute(event.get("workspaceId").asString(), payload, report, current.stop());
            } catch (RuntimeException e) {
                log.error("Run {} broke off", run, e);
                report.brokeOff();
            } finally {
                beat.cancel(false);
                going = null;
                container.resume();
                MDC.remove("correlationId");
            }
        });
    }

    @PreDestroy
    void stop() throws InterruptedException {
        stopping = true;
        Going now = going;
        if (now != null) {
            now.stop().now("WORKER_STOPPED");
        }
        browserThread.shutdown();
        browserThread.awaitTermination(8, TimeUnit.SECONDS);
        heartbeats.shutdownNow();
    }

    private final class Report implements RunExecutor.Reporter {
        private final JsonNode event;
        private final String run;
        private final Map<String, Object> ids;
        private volatile Instant startedAt = Instant.now();
        private volatile int tests;

        Report(JsonNode event) {
            this.event = event;
            this.run = event.at("/payload/runId").asString();
            this.ids = Map.of("runId", run, "executionId", event.at("/payload/executionId").asString());
        }

        private void send(String topic, String key, Map<String, Object> more) {
            Map<String, Object> payload = new HashMap<>(ids);
            payload.putAll(more);
            String message = contracts.build(topic, UUID.fromString(event.get("correlationId").asString()), UUID.fromString(event.get("eventId").asString()),
                    UUID.fromString(event.get("workspaceId").asString()), key, payload);
            try {
                kafka.send(topic, run, message).get(45, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Stopped before a result was sent", e);
            } catch (Exception e) {
                throw new IllegalStateException("A result could not be sent", e);
            }
        }

        private void progress(String kind, Map<String, Object> more) {
            Map<String, Object> payload = new HashMap<>(Map.of("kind", kind, "workerId", workerId));
            payload.putAll(more);
            send(Topics.EXECUTION_RUN_PROGRESSED, UUID.randomUUID().toString(), payload);
        }

        void heartbeat() {
            try {
                progress("HEARTBEAT", Map.of());
            } catch (RuntimeException e) {
                log.warn("A heartbeat was not sent: {}", e.getMessage());
            }
        }

        @Override
        public void started() {
            startedAt = Instant.now();
            progress("STARTED", Map.of());
        }

        private static Map<String, Object> contract(CaseRunner.StepResult s) {
            Map<String, Object> map = new LinkedHashMap<>(Map.of("stepKey", s.stepKey(), "sequence", s.sequence(), "action", s.action(), "status", s.status(), "startedAt", s.startedAt().toString(),
                    "durationMs", s.durationMs()));
            put(map, "expectedSummary", s.expected());
            put(map, "actualSummary", s.actual());
            put(map, "errorType", s.errorType());
            put(map, "errorMessageRedacted", s.message());
            put(map, "locatorMatchCount", s.matches());
            return map;
        }

        private static void put(Map<String, Object> map, String name, Object value) {
            if (value != null) {
                map.put(name, value);
            }
        }

        @Override
        public void step(String versionId, int attempt, CaseRunner.StepResult step) {
            progress("STEP_COMPLETED", Map.of("testCaseVersionId", versionId, "attempt", attempt, "step", contract(step)));
        }

        @Override
        public void test(JsonNode test, int attempt, CaseRunner.Result r, List<Map<String, Object>> artifacts) {
            String versionId = test.get("testCaseVersionId").asString();
            Map<String, Object> payload = new HashMap<>(Map.of("testCaseId", test.get("testCaseId").asString(), "testCaseVersionId", versionId, "attempt", attempt, "status", r.status(),
                    "startedAt", r.startedAt().toString(), "completedAt", r.completedAt().toString(), "durationMs", Duration.between(r.startedAt(), r.completedAt()).toMillis(),
                    "steps", r.steps().stream().map(Report::contract).toList(), "artifacts", artifacts, "workerVersion", version));
            put(payload, "failure", r.failure());
            send(Topics.EXECUTION_TEST_COMPLETED, run + ":" + versionId + ":" + attempt, payload);
            tests++;
        }

        @Override
        public void completed(String status, Instant started, Map<String, Integer> counts, int attempts, String errorCode, String buildLabel) {
            Map<String, Object> payload = new HashMap<>(Map.of("status", status, "startedAt", started.toString(), "completedAt", Instant.now().toString(),
                    "durationMs", Duration.between(started, Instant.now()).toMillis(), "counts", counts, "attemptCount", attempts, "workerVersion", version));
            put(payload, "errorCode", errorCode);
            put(payload, "buildLabel", buildLabel);
            send(Topics.EXECUTION_RUN_COMPLETED, run, payload);
        }

        void brokeOff() {
            try {
                completed("ERROR", startedAt, Map.of("passed", 0, "failed", 0, "error", 0, "skipped", 0, "timedOut", 0, "cancelled", 0), tests, "WORKER_FAILED", null);
            } catch (RuntimeException e) {
                log.error("Core could not be told. It will notice the missing heartbeats");
            }
        }
    }
}
