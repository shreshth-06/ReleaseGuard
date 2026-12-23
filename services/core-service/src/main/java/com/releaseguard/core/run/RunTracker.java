package com.releaseguard.core.run;

import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.auth.Role;
import com.releaseguard.core.common.CorrelationIdFilter;
import com.releaseguard.core.messaging.ContractViolationException;
import com.releaseguard.core.messaging.Outbox;
import com.releaseguard.core.messaging.Topics;
import com.releaseguard.core.run.Runs.Open;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@Service
class RunTracker {

    private static final Logger log = LoggerFactory.getLogger(RunTracker.class);
    private static final Map<String, String> NAMES = Map.of("SCREENSHOT", "screenshot-%02d.png", "TRACE_ZIP", "trace-%02d.zip", "CONSOLE_LOG", "console-%02d.txt",
            "NETWORK_SUMMARY", "network-%02d.json");

    private final Runs runs;
    private final Outbox outbox;
    private final RunFeed feed;
    private final Classifications classifications;
    private final MeterRegistry metrics;

    RunTracker(Runs runs, Outbox outbox, RunFeed feed, Classifications classifications, MeterRegistry metrics) {
        this.classifications = classifications;
        this.runs = runs;
        this.outbox = outbox;
        this.feed = feed;
        this.metrics = metrics;
    }

    @Transactional
    void received(String topic, JsonNode event) {
        JsonNode p = event.get("payload");
        UUID id = UUID.fromString(p.get("runId").asString());
        Open run = runs.lock(UUID.fromString(event.get("workspaceId").asString()), id)
                .filter(r -> r.executionId().toString().equals(p.get("executionId").asString())).orElse(null);
        if (run == null) {
            return;
        }
        Instant at = Instant.parse(event.get("occurredAt").asString());
        boolean starting = p.path("kind").asString("").equals("STARTED");
        if (run.ended()) {
            if (starting) {
                tellWorker(run);
            }
            return;
        }
        String worker = p.path("workerId").asString(null);
        if (worker != null && run.workerId() != null && !worker.equals(run.workerId())) {
            log.warn("{} is already carried out by another Worker. Message ignored", run.displayKey());
            return;
        }
        runs.alive(id, worker, at);
        switch (topic) {
            case Topics.EXECUTION_RUN_PROGRESSED -> {
                if (p.get("kind").asString().equals("STEP_COMPLETED")) {
                    step(run, p);
                }
            }
            case Topics.EXECUTION_TEST_COMPLETED -> test(run, p);
            case Topics.EXECUTION_RUN_COMPLETED -> runs.completion(id, p);
            default -> throw new IllegalArgumentException(topic);
        }
        Open now = runs.lock(run.workspaceId(), id).orElseThrow();
        if (now.completion() != null && runs.endedAttempts(id) >= now.completion().get("attemptCount").asInt()) {
            end(now, now.completion().get("status").asString(), now.completion().path("errorCode").asString(null), now.completion().get("durationMs").asLong());
        } else {
            feed.changed(id, "RUNNING", false);
        }
    }

    private UUID caseOf(Open run, JsonNode p) {
        return runs.caseOf(run.id(), UUID.fromString(p.get("testCaseVersionId").asString()))
                .orElseThrow(() -> new ContractViolationException("A result names a test that is not part of its run"));
    }

    private void step(Open run, JsonNode p) {
        UUID runCase = caseOf(run, p);
        Instant started = Instant.parse(p.at("/step/startedAt").asString());
        runs.attempt(runCase, p.get("attempt").asInt(), started).ifPresent(attempt -> {
            runs.caseRunning(runCase, started);
            runs.step(attempt, p.get("step"));
        });
    }

    private void test(Open run, JsonNode p) {
        UUID runCase = caseOf(run, p);
        int number = p.get("attempt").asInt();
        var attempt = runs.attempt(runCase, number, Instant.parse(p.get("startedAt").asString()));
        if (attempt.isEmpty()) {
            return;
        }
        p.get("steps").forEach(step -> runs.step(attempt.get(), step));
        String folder = run.workspaceId() + "/" + run.id() + "/";
        int sequence = 0;
        for (JsonNode a : p.get("artifacts")) {
            if (a.has("objectKey") && (!a.get("objectKey").asString().startsWith(folder) || a.get("objectKey").asString().contains(".."))) {
                throw new ContractViolationException("An artifact lies outside its run");
            }
            sequence++;
            String type = a.get("type").asString();
            runs.artifact(run, runCase, attempt.get(), sequence, NAMES.get(type).formatted(sequence), a);
            if (a.get("state").asString().equals("UPLOAD_FAILED")) {
                metrics.counter("rg.artifact.upload.failures", "type", type).increment();
            }
        }
        runs.endAttempt(attempt.get(), runCase, number, p);
    }

    private void end(Open run, String reported, String code, Long durationMs) {
        runs.closeRest(run.id(), reported);
        List<String> results = runs.caseStatuses(run.id());
        String status = reported;
        if (reported.equals("PASSED") || reported.equals("FAILED")) {
            status = results.contains("ERROR") || results.contains("SKIPPED") || results.contains("CANCELLED") ? "ERROR"
                    : results.contains("FAILED") || results.contains("TIMED_OUT") ? "FAILED" : "PASSED";
        }
        runs.end(run.id(), status, code, durationMs);
        classifications.runEnded(run.workspaceId(), run.id());
        metrics.counter("rg.test.runs", "status", status).increment();
        feed.changed(run.id(), status, true);
        log.info("{} ended as {}{}", run.displayKey(), status, code == null ? "" : " (" + code + ")");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    void cancel(Open run, CurrentUser user) {
        runs.cancelRequested(run.id(), user.id());
        tellWorker(run);
        if (run.status().equals("QUEUED")) {
            end(run, "CANCELLED", null, null);
        } else {
            feed.changed(run.id(), run.status(), false);
        }
    }

    private void tellWorker(Open run) {
        outbox.add(new CurrentUser(run.requestedBy(), "", "", false, run.workspaceId(), Role.VIEWER), Topics.EXECUTION_CANCELLATION_REQUESTED, "TEST_RUN", run.id(),
                Map.of("runId", run.id().toString(), "executionId", run.executionId().toString(), "requestedAt", Instant.now().toString()));
    }

    // Shreshth :: A run is never restarted automatically: its first steps may already have changed something.
    @Transactional
    void endOverdue() {
        for (Open run : runs.lockOverdue()) {
            if (run.cancelRequested()) {
                giveUp(run, "CANCELLED", "WORKER_LOST");
            } else {
                giveUp(run, "ERROR", run.completion() == null ? "WORKER_LOST" : "RESULTS_MISSING");
            }
        }
    }

    @Transactional
    void endExpired() {
        runs.lockExpired().forEach(run -> giveUp(run, "ERROR", "RUN_EXPIRED"));
    }

    @Transactional
    void endLost(UUID id) {
        runs.lockQueued(id).ifPresent(run -> giveUp(run, "ERROR", "REQUEST_LOST"));
    }

    private void giveUp(Open run, String status, String code) {
        MDC.put(CorrelationIdFilter.KEY, run.correlationId().toString());
        try {
            tellWorker(run);
            end(run, status, code, null);
        } finally {
            MDC.remove(CorrelationIdFilter.KEY);
        }
    }
}
