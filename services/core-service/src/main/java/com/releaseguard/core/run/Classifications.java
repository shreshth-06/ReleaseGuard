package com.releaseguard.core.run;

import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.auth.Role;
import com.releaseguard.core.messaging.ContractViolationException;
import com.releaseguard.core.messaging.Outbox;
import com.releaseguard.core.messaging.Topics;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
class Classifications {

    record Flakiness(String status, int comparableRuns, Integer passes, Integer failures, BigDecimal riskScore, boolean flaky) {
    }

    record Classification(int attempt, String status, String category, BigDecimal score, String reason, String modelVersion, List<String> signals, Flakiness flakiness,
                          Instant requestedAt, Instant completedAt) {
    }

    private record Failure(UUID result, int attempt, String signals, String message) {
    }

    private static final Logger log = LoggerFactory.getLogger(Classifications.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String FAILURES = """
            SELECT c.id AS result, a.attempt_number AS attempt, a.failure_signals::text AS signals, a.error_message_redacted AS message
            FROM test_run_cases c JOIN test_case_attempts a ON a.test_run_case_id = c.id
            WHERE c.status IN ('FAILED', 'ERROR', 'TIMED_OUT') AND a.failure_signals IS NOT NULL
              AND a.attempt_number = (SELECT max(attempt_number) FROM test_case_attempts WHERE test_run_case_id = c.id) AND\s""";
    private static final String HISTORY = """
            SELECT c.status AS outcome, r.browser, (r.environment_snapshot->>'configurationVersion')::int AS environment_version, r.target_build_label
            FROM test_run_cases mine JOIN test_runs now ON now.id = mine.test_run_id
            JOIN test_run_cases c ON c.test_case_version_id = mine.test_case_version_id JOIN test_runs r ON r.id = c.test_run_id
            WHERE mine.id = ? AND r.environment_id = now.environment_id AND r.environment_snapshot->>'configurationVersion' = now.environment_snapshot->>'configurationVersion'
              AND r.browser = now.browser AND r.target_build_label = now.target_build_label AND r.status NOT IN ('QUEUED', 'RUNNING')
              AND c.status IN ('PASSED', 'FAILED', 'TIMED_OUT') AND r.completed_at <= now.completed_at
            ORDER BY r.completed_at DESC, r.id LIMIT 10""";

    private final JdbcClient jdbc;
    private final Outbox outbox;
    private final MeterRegistry metrics;
    private final Duration timeout;

    Classifications(JdbcClient jdbc, Outbox outbox, MeterRegistry metrics, @Value("${releaseguard.classification-timeout:PT10M}") Duration timeout) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.metrics = metrics;
        this.timeout = timeout;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    void runEnded(UUID workspace, UUID run) {
        CurrentUser core = new CurrentUser(null, "", "", false, workspace, Role.VIEWER);
        jdbc.sql(FAILURES + "c.test_run_id = ? ORDER BY c.sequence_no").param(run).query(Failure.class).list().forEach(failure -> ask(core, failure));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    boolean again(CurrentUser user, UUID result) {
        return jdbc.sql(FAILURES + "c.id = ?").param(result).query(Failure.class).optional().map(failure -> ask(user, failure)).orElse(false);
    }

    private boolean ask(CurrentUser user, Failure failure) {
        int changed = jdbc.sql("""
                INSERT INTO failure_classifications (id, test_run_case_id, attempt_number, status) VALUES (?, ?, ?, 'PENDING')
                ON CONFLICT (test_run_case_id, attempt_number) DO UPDATE SET status = 'PENDING', requested_at = now() WHERE failure_classifications.status = 'FAILED'""")
                .params(UUID.randomUUID(), failure.result(), failure.attempt()).update();
        if (changed == 0) {
            return false;
        }
        Map<String, Object> observed = new LinkedHashMap<>();
        JSON.readTree(failure.signals()).properties().forEach(e -> observed.put(e.getKey(), e.getValue()));
        observed.put("errorMessageRedacted", failure.message() == null ? "" : failure.message());
        Map<String, String> builds = new LinkedHashMap<>();
        List<Map<String, Object>> history = jdbc.sql(HISTORY).param(failure.result()).query((r, n) -> Map.<String, Object>of("outcome", r.getString("outcome"),
                "browser", r.getString("browser"), "environmentVersion", r.getInt("environment_version"), "buildLabel", builds.computeIfAbsent(r.getString("target_build_label"), label -> "build-" + (builds.size() + 1)))).list();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("resultId", failure.result().toString());
        payload.put("runId", jdbc.sql("SELECT test_run_id FROM test_run_cases WHERE id = ?").param(failure.result()).query(UUID.class).single().toString());
        payload.put("attempt", failure.attempt());
        payload.put("failure", observed);
        payload.put("history", history);
        outbox.addUnsigned(user, Topics.FAILURE_CLASSIFICATION_REQUESTED, "TEST_RESULT", failure.result(), failure.result() + ":" + failure.attempt(), payload);
        return true;
    }

    @Transactional
    void received(JsonNode event) {
        JsonNode p = event.get("payload");
        if (!p.get("classificationSource").asString().equals("ML")) {
            throw new ContractViolationException("Flakiness belongs in flakyRisk, not in the category");
        }
        UUID result = UUID.fromString(p.get("resultId").asString());
        JsonNode summary = p.get("featureSummary");
        JsonNode risk = p.path("flakyRisk");
        boolean calculated = risk.path("status").asString("").equals("CALCULATED") && risk.has("riskScore") && risk.get("comparableRuns").asInt() >= 5;
        int changed = jdbc.sql("""
                UPDATE failure_classifications f SET status = 'COMPLETED', completed_at = now(), classification_id = ?, category = ?, reason = ?, model_version = ?, model_score = ?,
                    is_low_confidence = ?, signals = ?::jsonb, input_feature_version = ?, flaky_status = ?, comparable_runs = ?, comparable_passes = ?, comparable_failures = ?, flaky_risk = ?
                FROM test_run_cases c JOIN test_runs r ON r.id = c.test_run_id
                WHERE f.test_run_case_id = c.id AND c.id = ? AND f.attempt_number = ? AND f.status <> 'COMPLETED' AND r.workspace_id = ?""")
                .params(UUID.fromString(p.get("classificationId").asString()), p.get("category").asString(), shortText(summary, "reason", 40), p.get("modelVersion").asString(),
                        p.get("score").decimalValue(), p.get("isLowConfidence").asBoolean(), p.get("signals").toString(), shortText(summary, "featureVersion", 32),
                        calculated ? "CALCULATED" : "INSUFFICIENT_HISTORY", risk.path("comparableRuns").asInt(0), count(summary, "comparablePasses"), count(summary, "comparableFailures"),
                        calculated ? risk.get("riskScore").decimalValue() : null, result, p.get("attempt").asInt(), UUID.fromString(event.get("workspaceId").asString())).update();
        if (changed == 0) {
            log.info("Classification of {} was already there or not asked for. Ignored", result);
            return;
        }
        metrics.counter("rg.ml.classifications", "category", p.get("category").asString()).increment();
        log.info("Result {} classified as {} by {}", result, p.get("category").asString(), p.get("modelVersion").asString());
    }

    private static String shortText(JsonNode node, String name, int max) {
        String text = node.path(name).asString(null);
        return text == null || text.length() > max ? null : text;
    }

    private static Integer count(JsonNode node, String name) {
        return node.path(name).isInt() ? node.get(name).asInt() : null;
    }

    @Transactional
    void endOverdue() {
        int late = jdbc.sql("UPDATE failure_classifications SET status = 'FAILED' WHERE status = 'PENDING' AND requested_at < now() - make_interval(secs => ?)")
                .param(timeout.toSeconds()).update();
        if (late > 0) {
            metrics.counter("rg.ml.classifications.overdue").increment(late);
            log.warn("{} classifications got no answer in time. QA Intelligence may be down", late);
        }
    }

    Optional<Classification> find(UUID result) {
        return jdbc.sql("SELECT * FROM failure_classifications WHERE test_run_case_id = ? ORDER BY attempt_number DESC LIMIT 1").param(result).query((r, n) -> {
            boolean answered = r.getString("status").equals("COMPLETED");
            BigDecimal risk = r.getBigDecimal("flaky_risk");
            var flakiness = !answered ? null : new Flakiness(r.getString("flaky_status"), r.getInt("comparable_runs"), r.getObject("comparable_passes", Integer.class),
                    r.getObject("comparable_failures", Integer.class), risk, risk != null && risk.signum() > 0);
            return new Classification(r.getInt("attempt_number"), r.getString("status"), r.getString("category"), r.getBigDecimal("model_score"), r.getString("reason"),
                    r.getString("model_version"), answered ? JSON.readTree(r.getString("signals")).valueStream().map(JsonNode::asString).toList() : List.of(), flakiness,
                    r.getObject("requested_at", OffsetDateTime.class).toInstant(), answered ? r.getObject("completed_at", OffsetDateTime.class).toInstant() : null);
        }).optional();
    }
}
