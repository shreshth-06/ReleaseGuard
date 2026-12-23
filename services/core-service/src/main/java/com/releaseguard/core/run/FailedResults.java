package com.releaseguard.core.run;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class FailedResults {

    public record Result(UUID id, String status, int attemptCount, String failureSummary, UUID runId, String runKey, boolean runEnded, UUID projectId, UUID environmentId, String environment,
                         UUID testCaseId, UUID testCaseVersionId, String testKey, String title, String objective, int versionNumber, UUID requirementVersionId, String browser,
                         int stepTimeoutSeconds, int environmentVersion, String buildLabel, String healthPath) {

        public boolean failed() {
            return List.of("FAILED", "ERROR", "TIMED_OUT").contains(status);
        }
    }

    public record File(UUID id, String type, String fileName, String state, String reasonCode, String stepKey) {
    }

    public record Try(int number, String status, Long durationMs, String errorType, String message, Map<String, Object> signals, List<File> files) {
    }

    public record Step(int attempt, String key, String action, String locator, String status, long durationMs, String expected, String actual, String errorType, String message) {
    }

    public record Suggestion(UUID id, String status, String category, BigDecimal score, String reason, boolean calculated, int comparableRuns, Integer passes, Integer failures, boolean flaky) {
    }

    public record Passed(Boolean sameBuild, boolean sameSettings) {
    }

    private static final Logger log = LoggerFactory.getLogger(FailedResults.class);
    private final JdbcClient jdbc;
    private final Runs runs;
    private final Evidence evidence;

    FailedResults(JdbcClient jdbc, Runs runs, Evidence evidence) {
        this.jdbc = jdbc;
        this.runs = runs;
        this.evidence = evidence;
    }

    public Optional<Result> find(UUID workspace, UUID id) {
        return jdbc.sql("""
                SELECT c.id, c.status, c.attempt_count, c.failure_summary, r.id AS run_id, r.display_key AS run_key, r.completed_at IS NOT NULL AS run_ended, r.project_id, r.environment_id,
                    e.name AS environment, c.test_case_id, c.test_case_version_id, t.display_key AS test_key, v.title, v.objective, v.version_number, v.requirement_version_id, r.browser,
                    r.step_timeout_seconds, (r.environment_snapshot->>'configurationVersion')::int AS environment_version, r.target_build_label AS build_label,
                    r.environment_snapshot->>'healthCheckPath' AS health_path
                FROM test_run_cases c JOIN test_runs r ON r.id = c.test_run_id JOIN environments e ON e.id = r.environment_id JOIN test_cases t ON t.id = c.test_case_id
                JOIN test_case_versions v ON v.id = c.test_case_version_id WHERE r.workspace_id = ? AND c.id = ?""").params(workspace, id).query(Result.class).optional();
    }

    public List<Try> tries(UUID workspace, UUID result) {
        return runs.attempts(workspace, result).stream().map(a -> new Try(a.attempt(), a.status(), a.durationMs(), a.errorType(), a.errorMessage(), a.signals(),
                a.artifacts().stream().map(f -> new File(f.id(), f.type(), f.fileName(), f.state(), f.reasonCode(), f.stepKey())).toList())).toList();
    }

    public List<Step> steps(UUID result) {
        return runs.steps(result).stream().map(s -> new Step(s.attempt(), s.stepKey(), s.action(), s.locator(), s.status(), s.durationMs(), s.expected(), s.actual(), s.errorType(), s.errorMessage())).toList();
    }

    public Optional<Suggestion> suggestion(UUID result) {
        return jdbc.sql("SELECT * FROM failure_classifications WHERE test_run_case_id = ? ORDER BY attempt_number DESC LIMIT 1").param(result).query((r, n) -> {
            BigDecimal risk = r.getBigDecimal("flaky_risk");
            return new Suggestion(r.getObject("id", UUID.class), r.getString("status"), r.getString("category"), r.getBigDecimal("model_score"), r.getString("reason"),
                    "CALCULATED".equals(r.getString("flaky_status")), r.getInt("comparable_runs"), r.getObject("comparable_passes", Integer.class),
                    r.getObject("comparable_failures", Integer.class), risk != null && risk.signum() > 0);
        }).optional();
    }

    public Optional<Passed> lastPass(UUID result) {
        return jdbc.sql("""
                SELECT r.target_build_label = now.target_build_label AS same_build, r.environment_snapshot->>'configurationVersion' = now.environment_snapshot->>'configurationVersion' AS same_settings
                FROM test_run_cases mine JOIN test_runs now ON now.id = mine.test_run_id
                JOIN test_run_cases c ON c.test_case_version_id = mine.test_case_version_id JOIN test_runs r ON r.id = c.test_run_id
                WHERE mine.id = ? AND c.status = 'PASSED' AND r.environment_id = now.environment_id AND r.completed_at < now.completed_at
                ORDER BY r.completed_at DESC, r.id LIMIT 1""").param(result).query(Passed.class).optional();
    }

    public Optional<String> log(UUID workspace, UUID file) {
        try {
            return Optional.of(evidence.text(workspace, file));
        } catch (EvidenceStore.Unavailable e) {
            log.warn("Evidence {} cannot be read for an investigation: {}", file, e.getMessage());
            return Optional.empty();
        }
    }

    public int filesOfRun(UUID run, List<UUID> files) {
        return files.isEmpty() ? 0 : jdbc.sql("SELECT count(*) FROM artifacts WHERE test_run_id = :run AND id IN (:files)").param("run", run).param("files", files).query(Integer.class).single();
    }
}
