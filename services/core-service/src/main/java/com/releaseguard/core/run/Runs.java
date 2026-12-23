package com.releaseguard.core.run;

import com.releaseguard.core.common.Paging;
import com.releaseguard.core.testcase.TestCaseService.Runnable;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Repository
class Runs {

    record ProjectRef(UUID id, String projectKey, String name) {
    }

    record Ref(UUID id, String name) {
    }

    record Person(UUID id, String displayName) {
    }

    record RunRef(UUID id, String displayKey) {
    }

    record Counts(int total, int queued, int running, int passed, int failed, int error, int timedOut, int skipped, int cancelled) {
    }

    record Row(UUID id, String displayKey, ProjectRef project, Ref environment, String status, String errorCode, boolean cancelRequested, Counts counts,
               String trigger, RunRef rerunOf, RegressionSource regressionFor, Person startedBy, Instant queuedAt, Instant startedAt, Instant completedAt, Long durationMs) {
    }

    record RegressionSource(String type, UUID id, String displayKey) {
    }

    record Settings(String browser, String executionMode, int retryCount, int stepTimeoutSeconds, int overallTimeoutSeconds, boolean captureScreenshots,
                    boolean captureTrace, boolean captureConsoleNetworkSummary) {
    }

    record More(Settings settings, String runNote, String buildLabel, int environmentVersion, String workerVersion, boolean unsent) {
    }

    record CaseRow(UUID resultId, UUID testCaseId, UUID testCaseVersionId, String displayKey, String title, int versionNumber, int sequence, String status,
                   int attempts, boolean passedOnRetry, String failureSummary, Instant startedAt, Instant completedAt, Long durationMs) {
    }

    record Artifact(UUID id, UUID resultId, UUID runId, int attempt, String type, String state, String scanStatus, String reasonCode, String stepKey,
                    String fileName, String contentType, Long sizeBytes, String sha256, Instant createdAt) {
    }

    record Follow(UUID id, String displayKey, String status) {
    }

    record Attempt(int attempt, String status, Instant startedAt, Instant completedAt, Long durationMs, String errorType, String errorMessage,
                   Map<String, Object> signals, List<Artifact> artifacts) {
    }

    record StepRow(int attempt, String stepKey, int sequence, String action, String locator, String status, Instant startedAt, long durationMs, String expected,
                   String actual, String errorType, String errorMessage, Integer locatorMatchCount) {
    }

    record Filter(String q, String status, UUID projectId, String environment, UUID startedBy, String trigger, Instant from, Instant to) {
    }

    record Open(UUID id, UUID workspaceId, UUID projectId, String displayKey, UUID executionId, String status, String workerId, boolean cancelRequested,
                JsonNode completion, UUID requestedBy, UUID correlationId, Instant startedAt) {
        boolean ended() {
            return !status.equals("QUEUED") && !status.equals("RUNNING");
        }
    }

    record Existing(UUID id, String requestHash) {
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String FROM = """
             FROM test_runs r JOIN projects p ON p.id = r.project_id JOIN environments e ON e.id = r.environment_id JOIN users u ON u.id = r.requested_by
            LEFT JOIN test_runs o ON o.id = r.rerun_of LEFT JOIN regression_runs g ON g.test_run_id = r.id LEFT JOIN bug_reports gb ON gb.id = g.bug_id
            LEFT JOIN requirements gq ON gq.id = g.requirement_id LEFT JOIN test_cases gt ON gt.id = g.test_case_id WHERE r.workspace_id = ?""";
    private static final String ROW = """
            SELECT r.*, p.project_key, p.name AS project_name, e.name AS environment_name, u.display_name, o.display_key AS rerun_key, n.*,
                g.source_type, coalesce(gb.id, gq.id, gt.id) AS source_id, coalesce(gb.display_key, gq.display_key, gt.display_key) AS source_key
            """ + FROM.replace(" WHERE ", """

            CROSS JOIN LATERAL (SELECT count(*) AS total, count(*) FILTER (WHERE c.status = 'QUEUED') AS n_queued, count(*) FILTER (WHERE c.status = 'RUNNING') AS n_running,
                count(*) FILTER (WHERE c.status = 'PASSED') AS n_passed, count(*) FILTER (WHERE c.status = 'FAILED') AS n_failed, count(*) FILTER (WHERE c.status = 'ERROR') AS n_error,
                count(*) FILTER (WHERE c.status = 'TIMED_OUT') AS n_timed_out, count(*) FILTER (WHERE c.status = 'SKIPPED') AS n_skipped, count(*) FILTER (WHERE c.status = 'CANCELLED') AS n_cancelled
                FROM test_run_cases c WHERE c.test_run_id = r.id) n WHERE\s""");
    private static final String CASE = """
            SELECT c.*, t.display_key, v.title, v.version_number FROM test_run_cases c JOIN test_runs r ON r.id = c.test_run_id
            JOIN test_case_versions v ON v.id = c.test_case_version_id JOIN test_cases t ON t.id = c.test_case_id WHERE r.workspace_id = ?""";
    private static final String ARTIFACT = """
            SELECT a.*, t.attempt_number FROM artifacts a JOIN test_case_attempts t ON t.id = a.attempt_id WHERE a.workspace_id = ?""";
    private static final String OPEN = "SELECT * FROM test_runs WHERE ";

    private final JdbcClient jdbc;

    Runs(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        var time = row.getObject(column, OffsetDateTime.class);
        return time == null ? null : time.toInstant();
    }

    private static OffsetDateTime time(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private static UUID uuid(ResultSet row, String column) throws SQLException {
        return row.getObject(column, UUID.class);
    }

    private static Row row(ResultSet r, int n) throws SQLException {
        UUID rerun = uuid(r, "rerun_of");
        return new Row(uuid(r, "id"), r.getString("display_key"), new ProjectRef(uuid(r, "project_id"), r.getString("project_key"), r.getString("project_name")),
                new Ref(uuid(r, "environment_id"), r.getString("environment_name")), r.getString("status"), r.getString("error_code"),
                r.getObject("cancel_requested_at") != null, new Counts(r.getInt("total"), r.getInt("n_queued"), r.getInt("n_running"), r.getInt("n_passed"),
                r.getInt("n_failed"), r.getInt("n_error"), r.getInt("n_timed_out"), r.getInt("n_skipped"), r.getInt("n_cancelled")), r.getString("trigger_type"),
                rerun == null ? null : new RunRef(rerun, r.getString("rerun_key")),
                r.getString("source_type") == null ? null : new RegressionSource(r.getString("source_type"), uuid(r, "source_id"), r.getString("source_key")), new Person(uuid(r, "requested_by"), r.getString("display_name")),
                instant(r, "queued_at"), instant(r, "started_at"), instant(r, "completed_at"), r.getObject("duration_ms", Long.class));
    }

    private static CaseRow caseRow(ResultSet r, int n) throws SQLException {
        return new CaseRow(uuid(r, "id"), uuid(r, "test_case_id"), uuid(r, "test_case_version_id"), r.getString("display_key"), r.getString("title"), r.getInt("version_number"),
                r.getInt("sequence_no"), r.getString("status"), r.getInt("attempt_count"), r.getBoolean("passed_on_retry"), r.getString("failure_summary"),
                instant(r, "started_at"), instant(r, "completed_at"), r.getObject("duration_ms", Long.class));
    }

    private static Artifact artifact(ResultSet r, int n) throws SQLException {
        return new Artifact(uuid(r, "id"), uuid(r, "test_run_case_id"), uuid(r, "test_run_id"), r.getInt("attempt_number"), r.getString("artifact_type"), r.getString("state"),
                r.getString("scan_status"), r.getString("reason_code"), r.getString("step_key"), r.getString("file_name"), r.getString("content_type"),
                r.getObject("size_bytes", Long.class), r.getString("sha256"), instant(r, "created_at"));
    }

    private static Open open(ResultSet r, int n) throws SQLException {
        String completion = r.getString("completion");
        return new Open(uuid(r, "id"), uuid(r, "workspace_id"), uuid(r, "project_id"), r.getString("display_key"), uuid(r, "execution_id"), r.getString("status"),
                r.getString("worker_id"), r.getObject("cancel_requested_at") != null, completion == null ? null : JSON.readTree(completion), uuid(r, "requested_by"),
                uuid(r, "correlation_id"), instant(r, "started_at"));
    }

    Optional<Row> find(UUID workspace, UUID id) {
        return jdbc.sql(ROW + " AND r.id = ?").params(workspace, id).query(Runs::row).optional();
    }

    More more(UUID id) {
        return jdbc.sql("""
                SELECT r.*, (r.environment_snapshot->>'configurationVersion')::int AS environment_version, EXISTS (SELECT 1 FROM outbox_events x
                    WHERE x.aggregate_id = r.id AND x.published_at IS NULL AND x.created_at < now() - interval '3 seconds') AS unsent
                FROM test_runs r WHERE r.id = ?""").param(id)
                .query((r, n) -> new More(new Settings(r.getString("browser"), r.getString("execution_mode"), r.getInt("retry_count"), r.getInt("step_timeout_seconds"),
                        r.getInt("overall_timeout_seconds"), r.getBoolean("capture_screenshots"), r.getBoolean("capture_trace"), r.getBoolean("capture_summary")),
                        r.getString("run_note"), r.getString("target_build_label"), r.getInt("environment_version"), r.getString("worker_version"), r.getBoolean("unsent"))).single();
    }

    private static String where(Filter f, boolean withStatus, List<Object> values) {
        StringBuilder where = new StringBuilder();
        add(where, values, " AND lower(concat_ws(' ', r.display_key, p.project_key, p.name)) LIKE ?", f.q() == null ? null : Paging.contains(f.q()));
        add(where, values, " AND r.status = ?", withStatus ? f.status() : null);
        add(where, values, " AND r.project_id = ?", f.projectId());
        add(where, values, " AND e.name = ?", f.environment());
        add(where, values, " AND r.requested_by = ?", f.startedBy());
        add(where, values, " AND r.trigger_type = ?", f.trigger());
        add(where, values, " AND r.queued_at >= ?", time(f.from()));
        add(where, values, " AND r.queued_at < ?", time(f.to()));
        return where.toString();
    }

    private static void add(StringBuilder where, List<Object> values, String condition, Object value) {
        if (value != null) {
            where.append(condition);
            values.add(value);
        }
    }

    List<Row> list(UUID workspace, Filter filter, int limit, long offset) {
        List<Object> values = new ArrayList<>(List.of(workspace));
        String where = where(filter, true, values);
        values.add(limit);
        values.add(offset);
        return jdbc.sql(ROW + where + " ORDER BY r.queued_at DESC, r.id LIMIT ? OFFSET ?").params(values).query(Runs::row).list();
    }

    Map<String, Integer> counts(UUID workspace, Filter filter) {
        List<Object> values = new ArrayList<>(List.of(workspace));
        Map<String, Integer> counts = new LinkedHashMap<>();
        jdbc.sql("SELECT r.status, count(*) AS n" + FROM + where(filter, false, values) + " GROUP BY r.status").params(values)
                .query(r -> {
                    counts.put(r.getString("status"), r.getInt("n"));
                });
        return counts;
    }

    List<Person> people(UUID workspace) {
        return jdbc.sql("SELECT id, display_name FROM users WHERE id IN (SELECT requested_by FROM test_runs WHERE workspace_id = ?) ORDER BY lower(display_name), id")
                .param(workspace).query((r, n) -> new Person(uuid(r, "id"), r.getString("display_name"))).list();
    }

    List<CaseRow> cases(UUID workspace, UUID run) {
        return jdbc.sql(CASE + " AND r.id = ? ORDER BY c.sequence_no").params(workspace, run).query(Runs::caseRow).list();
    }

    Optional<CaseRow> result(UUID workspace, UUID id) {
        return jdbc.sql(CASE + " AND c.id = ?").params(workspace, id).query(Runs::caseRow).optional();
    }

    UUID runOf(UUID result) {
        return jdbc.sql("SELECT test_run_id FROM test_run_cases WHERE id = ?").param(result).query(UUID.class).single();
    }

    @SuppressWarnings("unchecked")
    List<Attempt> attempts(UUID workspace, UUID result) {
        var artifacts = jdbc.sql(ARTIFACT + " AND a.test_run_case_id = ? ORDER BY t.attempt_number, a.sequence_no").params(workspace, result).query(Runs::artifact).list();
        return jdbc.sql("SELECT * FROM test_case_attempts WHERE test_run_case_id = ? ORDER BY attempt_number").param(result).query((r, n) -> {
            int number = r.getInt("attempt_number");
            String signals = r.getString("failure_signals");
            return new Attempt(number, r.getString("status"), instant(r, "started_at"), instant(r, "completed_at"), r.getObject("duration_ms", Long.class), r.getString("error_type"),
                    r.getString("error_message_redacted"), signals == null ? null : JSON.readValue(signals, Map.class), artifacts.stream().filter(a -> a.attempt() == number).toList());
        }).list();
    }

    List<StepRow> steps(UUID result) {
        return jdbc.sql("""
                SELECT s.*, a.attempt_number, p.step_json->'locator' AS locator FROM test_step_results s JOIN test_case_attempts a ON a.id = s.attempt_id
                JOIN test_run_cases c ON c.id = a.test_run_case_id LEFT JOIN test_steps p ON p.test_case_version_id = c.test_case_version_id AND p.step_key = s.step_key
                WHERE c.id = ? ORDER BY a.attempt_number, s.sequence_no""").param(result)
                .query((r, n) -> new StepRow(r.getInt("attempt_number"), r.getString("step_key"), r.getInt("sequence_no"), r.getString("action"), locator(r.getString("locator")),
                        r.getString("status"), instant(r, "started_at"), r.getLong("duration_ms"), r.getString("expected_summary"), r.getString("actual_summary"),
                        r.getString("error_type"), r.getString("error_message_redacted"), r.getObject("locator_match_count", Integer.class))).list();
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> reasons(UUID run) {
        return jdbc.sql("SELECT reasons FROM regression_runs WHERE test_run_id = ?").param(run).query(String.class).optional().map(json -> (Map<String, Object>) JSON.readValue(json, Map.class)).orElse(Map.of());
    }

    List<Follow> investigations(UUID result) {
        return jdbc.sql("SELECT id, display_key, status FROM investigations WHERE test_run_case_id = ? ORDER BY created_at DESC, id").param(result).query(Follow.class).list();
    }

    List<Follow> bugs(UUID result) {
        return jdbc.sql("SELECT id, display_key, status FROM bug_reports WHERE test_run_case_id = ? ORDER BY created_at DESC, id").param(result).query(Follow.class).list();
    }

    private static String locator(String json) {
        if (json == null || json.equals("null")) {
            return null;
        }
        JsonNode l = JSON.readTree(json);
        String kind = l.path("strategy").asString("");
        return (kind.equals("ROLE") ? l.path("role").asString("") : kind.toLowerCase(java.util.Locale.ROOT).replace('_', ' ')) + " “" + l.path("value").asString("") + "”";
    }

    Optional<Artifact> artifact(UUID workspace, UUID id) {
        return jdbc.sql(ARTIFACT + " AND a.id = ?").params(workspace, id).query(Runs::artifact).optional();
    }

    String objectKey(UUID artifact) {
        return jdbc.sql("SELECT object_key FROM artifacts WHERE id = ?").param(artifact).query(String.class).single();
    }

    Optional<Existing> existing(UUID workspace, UUID user, String key) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))").param(workspace + "|" + user + "|" + key).query((r, n) -> 1).list();
        return jdbc.sql("SELECT id, request_hash FROM test_runs WHERE workspace_id = ? AND requested_by = ? AND idempotency_key = ?").params(workspace, user, key)
                .query((r, n) -> new Existing(uuid(r, "id"), r.getString("request_hash"))).optional();
    }

    void add(UUID id, UUID execution, UUID workspace, UUID project, String projectKey, UUID environment, Map<String, Object> snapshot, Settings s, String note, String trigger,
             UUID rerunOf, UUID user, String key, String hash, UUID correlation, List<Runnable> tests) {
        int number = jdbc.sql("UPDATE projects SET last_run_number = last_run_number + 1 WHERE id = ? RETURNING last_run_number").param(project).query(Integer.class).single();
        jdbc.sql("""
                INSERT INTO test_runs (id, display_key, workspace_id, project_id, environment_id, environment_snapshot, execution_id, status, browser, execution_mode, retry_count,
                    step_timeout_seconds, overall_timeout_seconds, capture_screenshots, capture_trace, capture_summary, run_note, trigger_type, rerun_of, requested_by,
                    idempotency_key, request_hash, correlation_id)
                VALUES (?, ?, ?, ?, ?, ?::jsonb, ?, 'QUEUED', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(id, "%s-RUN-%03d".formatted(projectKey, number), workspace, project, environment, JSON.writeValueAsString(snapshot), execution, s.browser(), s.executionMode(),
                        s.retryCount(), s.stepTimeoutSeconds(), s.overallTimeoutSeconds(), s.captureScreenshots(), s.captureTrace(), s.captureConsoleNetworkSummary(), note,
                        trigger, rerunOf, user, key, hash, correlation).update();
        int sequence = 0;
        for (Runnable test : tests) {
            jdbc.sql("INSERT INTO test_run_cases (id, test_run_id, test_case_id, test_case_version_id, sequence_no, status) VALUES (?, ?, ?, ?, ?, 'QUEUED')")
                    .params(UUID.randomUUID(), id, test.testCaseId(), test.versionId(), ++sequence).update();
        }
    }

    Optional<Open> lock(UUID workspace, UUID id) {
        return jdbc.sql(OPEN + "workspace_id = ? AND id = ? FOR UPDATE").params(workspace, id).query(Runs::open).optional();
    }

    List<Open> lockOverdue() {
        return jdbc.sql(OPEN + """
                status = 'RUNNING' AND (lease_expires_at < now() OR started_at + make_interval(secs => overall_timeout_seconds + 180) < now())
                LIMIT 20 FOR UPDATE SKIP LOCKED""").query(Runs::open).list();
    }

    List<Open> lockExpired() {
        return jdbc.sql(OPEN + "status = 'QUEUED' AND queued_at < now() - interval '24 hours 5 minutes' LIMIT 20 FOR UPDATE SKIP LOCKED").query(Runs::open).list();
    }

    Optional<Open> lockQueued(UUID id) {
        return jdbc.sql(OPEN + "id = ? AND status = 'QUEUED' FOR UPDATE").param(id).query(Runs::open).optional();
    }

    List<UUID> queuedAndSent() {
        return jdbc.sql("""
                SELECT r.id FROM test_runs r WHERE r.status = 'QUEUED'
                AND NOT EXISTS (SELECT 1 FROM outbox_events x WHERE x.aggregate_id = r.id AND x.published_at IS NULL)""").query(UUID.class).list();
    }

    void alive(UUID id, String worker, Instant started) {
        jdbc.sql("""
                UPDATE test_runs SET status = 'RUNNING', worker_id = coalesce(worker_id, ?), started_at = coalesce(started_at, ?), lease_expires_at = now() + interval '60 seconds'
                WHERE id = ?""").params(worker, time(started), id).update();
    }

    void cancelRequested(UUID id, UUID user) {
        jdbc.sql("UPDATE test_runs SET cancel_requested_at = now(), cancel_requested_by = ? WHERE id = ?").params(user, id).update();
    }

    Optional<UUID> caseOf(UUID run, UUID version) {
        return jdbc.sql("SELECT id FROM test_run_cases WHERE test_run_id = ? AND test_case_version_id = ?").params(run, version).query(UUID.class).optional();
    }

    Optional<UUID> attempt(UUID runCase, int number, Instant started) {
        jdbc.sql("INSERT INTO test_case_attempts (id, test_run_case_id, attempt_number, status, started_at) VALUES (?, ?, ?, 'RUNNING', ?) ON CONFLICT DO NOTHING")
                .params(UUID.randomUUID(), runCase, number, time(started)).update();
        return jdbc.sql("SELECT id FROM test_case_attempts WHERE test_run_case_id = ? AND attempt_number = ? AND completed_at IS NULL").params(runCase, number).query(UUID.class).optional();
    }

    void caseRunning(UUID runCase, Instant started) {
        jdbc.sql("UPDATE test_run_cases SET status = 'RUNNING', started_at = coalesce(started_at, ?), completed_at = NULL WHERE id = ?").params(time(started), runCase).update();
    }

    void step(UUID attempt, JsonNode s) {
        jdbc.sql("""
                INSERT INTO test_step_results (id, attempt_id, step_key, sequence_no, action, status, started_at, duration_ms, expected_summary, actual_summary, error_type,
                    error_message_redacted, locator_match_count) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING""")
                .params(UUID.randomUUID(), attempt, s.get("stepKey").asString(), s.get("sequence").asInt(), s.get("action").asString(), s.get("status").asString(),
                        time(Instant.parse(s.get("startedAt").asString())), s.get("durationMs").asLong(), s.path("expectedSummary").asString(null), s.path("actualSummary").asString(null),
                        s.path("errorType").asString(null), s.path("errorMessageRedacted").asString(null), s.has("locatorMatchCount") ? s.get("locatorMatchCount").asInt() : null).update();
    }

    void artifact(Open run, UUID runCase, UUID attempt, int sequence, String fileName, JsonNode a) {
        jdbc.sql("""
                INSERT INTO artifacts (id, workspace_id, project_id, test_run_id, test_run_case_id, attempt_id, step_key, sequence_no, artifact_type, state, scan_status, reason_code,
                    object_key, file_name, content_type, size_bytes, sha256) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(UUID.fromString(a.get("artifactId").asString()), run.workspaceId(), run.projectId(), run.id(), runCase, attempt, a.path("stepKey").asString(null), sequence,
                        a.get("type").asString(), a.get("state").asString(), a.get("scanStatus").asString(), a.path("reasonCode").asString(null), a.path("objectKey").asString(null), fileName,
                        a.path("contentType").asString(null), a.has("sizeBytes") ? a.get("sizeBytes").asLong() : null, a.path("sha256").asString(null)).update();
    }

    void endAttempt(UUID attempt, UUID runCase, int number, JsonNode p) {
        JsonNode failure = p.path("failure");
        String status = p.get("status").asString();
        String message = failure.path("errorMessageRedacted").asString(null);
        OffsetDateTime completed = time(Instant.parse(p.get("completedAt").asString()));
        jdbc.sql("UPDATE test_case_attempts SET status = ?, completed_at = ?, duration_ms = ?, error_type = ?, error_message_redacted = ?, failure_signals = ?::jsonb WHERE id = ?")
                .params(status, completed, p.get("durationMs").asLong(), failure.path("errorType").asString(null), message,
                        failure.isMissingNode() ? null : signals(failure), attempt).update();
        jdbc.sql("""
                UPDATE test_run_cases SET status = ?, attempt_count = ?, passed_on_retry = ?, failure_summary = coalesce(failure_summary, ?), started_at = coalesce(started_at, ?),
                    completed_at = ?, duration_ms = greatest(0, extract(epoch FROM (? - coalesce(started_at, ?))) * 1000) WHERE id = ?""")
                .params(status, number, status.equals("PASSED") && number > 1, message, time(Instant.parse(p.get("startedAt").asString())), completed, completed,
                        time(Instant.parse(p.get("startedAt").asString())), runCase).update();
    }

    private static String signals(JsonNode failure) {
        Map<String, Object> map = new LinkedHashMap<>();
        failure.properties().stream().filter(e -> !e.getKey().equals("errorMessageRedacted")).forEach(e -> map.put(e.getKey(), e.getValue()));
        return JSON.writeValueAsString(map);
    }

    void completion(UUID id, JsonNode payload) {
        jdbc.sql("UPDATE test_runs SET completion = ?::jsonb, worker_version = ?, target_build_label = ? WHERE id = ?")
                .params(payload.toString(), payload.get("workerVersion").asString(), payload.path("buildLabel").asString(null), id).update();
    }

    int endedAttempts(UUID run) {
        return jdbc.sql("SELECT count(*) FROM test_case_attempts a JOIN test_run_cases c ON c.id = a.test_run_case_id WHERE c.test_run_id = ? AND a.completed_at IS NOT NULL")
                .param(run).query(Integer.class).single();
    }

    List<String> caseStatuses(UUID run) {
        return jdbc.sql("SELECT status FROM test_run_cases WHERE test_run_id = ?").param(run).query(String.class).list();
    }

    void closeRest(UUID run, String status) {
        jdbc.sql("""
                UPDATE test_case_attempts SET status = ?, completed_at = now() WHERE completed_at IS NULL
                AND test_run_case_id IN (SELECT id FROM test_run_cases WHERE test_run_id = ?)""").params(status.equals("CANCELLED") ? "CANCELLED" : "ERROR", run).update();
        jdbc.sql("""
                UPDATE test_run_cases SET completed_at = now(), attempt_count = (SELECT count(*) FROM test_case_attempts a WHERE a.test_run_case_id = test_run_cases.id),
                    status = CASE WHEN ? = 'CANCELLED' THEN 'CANCELLED' WHEN status = 'RUNNING' THEN 'ERROR' ELSE 'SKIPPED' END
                WHERE test_run_id = ? AND status IN ('QUEUED', 'RUNNING')""").params(status, run).update();
    }

    void end(UUID run, String status, String errorCode, Long durationMs) {
        jdbc.sql("""
                UPDATE test_runs SET status = ?, error_code = ?, completed_at = now(), lease_expires_at = NULL,
                    duration_ms = coalesce(?, extract(epoch FROM (now() - started_at)) * 1000) WHERE id = ?""").params(status, errorCode, durationMs, run).update();
    }
}
