package com.releaseguard.core.investigation;

import com.releaseguard.core.ai.LlmGateway;
import com.releaseguard.core.common.Paging;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Repository
class Investigations {

    enum Status { PENDING_CLASSIFICATION, CLASSIFIED, ANALYSIS_PENDING, READY_FOR_REVIEW, REVIEWED, DISMISSED, FAILED }

    record ProjectRef(UUID id, String projectKey, String name) {
    }

    record Ref(UUID id, String displayKey) {
    }

    record TestRef(UUID id, String displayKey, String title, int versionNumber) {
    }

    record Decision(String by, Instant at, String dismissReason, boolean causeConfirmed, String category, String conclusion) {
    }

    record Row(UUID id, String displayKey, ProjectRef project, Ref run, UUID resultId, int attempt, TestRef test, String status, String errorCode, String modelCategory,
               BigDecimal modelScore, String outcome, String probableCategory, boolean simulated, String requestedBy, Instant createdAt, Instant completedAt, Decision decision, long version) {
    }

    record Use(String provider, String model, String promptVersion, int calls, Integer inputTokens, Integer outputTokens, BigDecimal estimatedCostUsd) {
    }

    record More(Use use, String summary, List<Item> evidence, JsonNode analysis, Ref bug) {
    }

    record Filter(String q, String status, String category, UUID projectId, UUID resultId, Instant from, Instant to, BigDecimal minScore, BigDecimal maxScore) {
    }

    record Task(UUID id, UUID workspaceId, UUID projectId, UUID resultId, UUID requestedBy, UUID correlationId) {
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration QUEUE_PATIENCE = Duration.ofMinutes(15);
    private static final String FROM = """
             FROM investigations i JOIN projects p ON p.id = i.project_id JOIN test_run_cases c ON c.id = i.test_run_case_id JOIN test_runs r ON r.id = c.test_run_id
            JOIN test_cases t ON t.id = c.test_case_id JOIN test_case_versions v ON v.id = c.test_case_version_id JOIN users u ON u.id = i.requested_by
            LEFT JOIN users d ON d.id = i.reviewed_by LEFT JOIN failure_classifications k ON k.id = i.failure_classification_id WHERE i.workspace_id = ?""";
    private static final String ROW = """
            SELECT i.*, p.project_key, p.name AS project_name, r.id AS run_id, r.display_key AS run_key, t.id AS test_id, t.display_key AS test_key, v.title AS test_title, v.version_number,
                u.display_name AS asker, d.display_name AS reviewer, k.category, k.model_score, i.analysis_json->>'outcome' AS outcome, i.analysis_json->>'probableCategory' AS probable_category""" + FROM;

    private final JdbcClient jdbc;

    Investigations(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Instant instant(ResultSet r, String column) throws SQLException {
        var time = r.getObject(column, OffsetDateTime.class);
        return time == null ? null : time.toInstant();
    }

    private static UUID uuid(ResultSet r, String column) throws SQLException {
        return r.getObject(column, UUID.class);
    }

    private static Row row(ResultSet r, int n) throws SQLException {
        return new Row(uuid(r, "id"), r.getString("display_key"), new ProjectRef(uuid(r, "project_id"), r.getString("project_key"), r.getString("project_name")),
                new Ref(uuid(r, "run_id"), r.getString("run_key")), uuid(r, "test_run_case_id"), r.getInt("attempt_number"),
                new TestRef(uuid(r, "test_id"), r.getString("test_key"), r.getString("test_title"), r.getInt("version_number")), r.getString("status"), r.getString("error_code"),
                r.getString("category"), r.getBigDecimal("model_score"), r.getString("outcome"), r.getString("probable_category"), r.getBoolean("simulated"), r.getString("asker"),
                instant(r, "created_at"), instant(r, "completed_at"), r.getString("reviewer") == null ? null : new Decision(r.getString("reviewer"), instant(r, "reviewed_at"),
                r.getString("dismiss_reason"), r.getBoolean("cause_confirmed"), r.getString("confirmed_category"), r.getString("conclusion")), r.getLong("version"));
    }

    Optional<Row> find(UUID workspace, UUID id) {
        return jdbc.sql(ROW + " AND i.id = ?").params(workspace, id).query(Investigations::row).optional();
    }

    Optional<Row> lock(UUID workspace, UUID id) {
        jdbc.sql("SELECT id FROM investigations WHERE workspace_id = ? AND id = ? FOR UPDATE").params(workspace, id).query(UUID.class).optional();
        return find(workspace, id);
    }

    More more(UUID id) {
        return jdbc.sql("""
                SELECT i.*, b.id AS bug_id, b.display_key AS bug_key, a.calls, a.input_tokens, a.output_tokens, a.cost FROM investigations i LEFT JOIN bug_reports b ON b.investigation_id = i.id
                CROSS JOIN LATERAL (SELECT count(*) AS calls, sum(input_tokens)::int AS input_tokens, sum(output_tokens)::int AS output_tokens, sum(estimated_cost_usd) AS cost
                                    FROM ai_calls WHERE investigation_id = i.id) a WHERE i.id = ?""").param(id).query((r, n) -> {
            String evidence = r.getString("evidence");
            String analysis = r.getString("analysis_json");
            return new More(new Use(r.getString("provider"), r.getString("model"), r.getString("prompt_version"), r.getInt("calls"), r.getObject("input_tokens", Integer.class),
                    r.getObject("output_tokens", Integer.class), r.getBigDecimal("cost")), r.getString("summary"),
                    evidence == null ? List.of() : List.of(JSON.readValue(evidence, Item[].class)), analysis == null ? null : JSON.readTree(analysis),
                    uuid(r, "bug_id") == null ? null : new Ref(uuid(r, "bug_id"), r.getString("bug_key")));
        }).single();
    }

    private static OffsetDateTime time(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private static String where(Filter f, boolean all, List<Object> values) {
        StringBuilder where = new StringBuilder();
        add(where, values, " AND lower(concat_ws(' ', i.display_key, r.display_key, p.project_key, p.name, t.display_key, v.title)) LIKE ?", f.q() == null ? null : Paging.contains(f.q()));
        add(where, values, " AND i.status = ?", all ? f.status() : null);
        add(where, values, " AND k.category = ?", all ? f.category() : null);
        add(where, values, " AND i.project_id = ?", f.projectId());
        add(where, values, " AND i.test_run_case_id = ?", f.resultId());
        add(where, values, " AND i.created_at >= ?", time(f.from()));
        add(where, values, " AND i.created_at < ?", time(f.to()));
        add(where, values, " AND k.model_score >= ?", f.minScore());
        add(where, values, " AND k.model_score <= ?", f.maxScore());
        return where.toString();
    }

    private static void add(StringBuilder where, List<Object> values, String condition, Object value) {
        if (value != null) {
            where.append(condition);
            values.add(value);
        }
    }

    List<Row> list(UUID workspace, Filter filter, Paging.Window window) {
        List<Object> values = new ArrayList<>(List.of(workspace));
        String where = where(filter, true, values);
        values.add(window.size());
        values.add(window.offset());
        return jdbc.sql(ROW + where + " ORDER BY i.created_at DESC, i.id LIMIT ? OFFSET ?").params(values).query(Investigations::row).list();
    }

    long count(UUID workspace, Filter filter) {
        List<Object> values = new ArrayList<>(List.of(workspace));
        return jdbc.sql("SELECT count(*)" + FROM + where(filter, true, values)).params(values).query(Long.class).single();
    }

    Map<String, Integer> counts(UUID workspace, Filter filter) {
        List<Object> values = new ArrayList<>(List.of(workspace));
        String where = where(filter, false, values);
        return jdbc.sql("""
                SELECT count(*) FILTER (WHERE i.status = 'READY_FOR_REVIEW') AS awaiting, count(*) FILTER (WHERE k.category = 'APPLICATION_BUG') AS bugs,
                    count(*) FILTER (WHERE k.category = 'TEST_SCRIPT_ERROR') AS scripts, count(*) FILTER (WHERE k.category IN ('ENVIRONMENT_FAILURE', 'NETWORK_FAILURE')) AS surroundings,
                    count(*) FILTER (WHERE k.category = 'UNKNOWN') AS unknown""" + FROM + where).params(values)
                .query((r, n) -> Map.of("awaitingReview", r.getInt("awaiting"), "applicationBug", r.getInt("bugs"), "testScriptError", r.getInt("scripts"),
                        "environmentOrNetwork", r.getInt("surroundings"), "unknown", r.getInt("unknown"))).single();
    }

    long[] recent(UUID workspace, UUID user) {
        jdbc.sql("SELECT id FROM workspaces WHERE id = ? FOR UPDATE").param(workspace).query(UUID.class).single();
        return jdbc.sql("""
                SELECT count(*) FILTER (WHERE requested_by = ? AND created_at > now() - interval '1 hour') AS mine, count(*) AS everyone
                FROM investigation_requests WHERE workspace_id = ? AND created_at > now() - interval '1 day'""").params(user, workspace)
                .query((r, n) -> new long[] {r.getLong("mine"), r.getLong("everyone")}).single();
    }

    private void requested(UUID id, UUID workspace, UUID user) {
        jdbc.sql("INSERT INTO investigation_requests (id, investigation_id, workspace_id, requested_by) VALUES (?, ?, ?, ?)").params(UUID.randomUUID(), id, workspace, user).update();
    }

    void add(UUID id, UUID workspace, UUID project, String projectKey, UUID result, int attempt, LlmGateway ai, String promptVersion, UUID user, UUID correlation) {
        int number = jdbc.sql("UPDATE projects SET last_investigation_number = last_investigation_number + 1 WHERE id = ? RETURNING last_investigation_number").param(project).query(Integer.class).single();
        jdbc.sql("""
                INSERT INTO investigations (id, display_key, workspace_id, project_id, test_run_case_id, attempt_number, status, provider, model, simulated, prompt_version, requested_by,
                    correlation_id, expires_at) VALUES (?, ?, ?, ?, ?, ?, 'PENDING_CLASSIFICATION', ?, ?, ?, ?, ?, ?, now() + make_interval(secs => ?))""")
                .params(id, "%s-INV-%03d".formatted(projectKey, number), workspace, project, result, attempt, ai.provider(), ai.model(), ai.simulated(), promptVersion, user, correlation,
                        QUEUE_PATIENCE.toSeconds()).update();
        requested(id, workspace, user);
        classified();
    }

    void retry(UUID id, UUID workspace, LlmGateway ai, String promptVersion, UUID user, UUID correlation) {
        jdbc.sql("""
                UPDATE investigations SET status = 'PENDING_CLASSIFICATION', error_code = NULL, completed_at = NULL, evidence = NULL, provider = ?, model = ?, simulated = ?, prompt_version = ?,
                    requested_by = ?, correlation_id = ?, expires_at = now() + make_interval(secs => ?), version = version + 1 WHERE id = ?""")
                .params(ai.provider(), ai.model(), ai.simulated(), promptVersion, user, correlation, QUEUE_PATIENCE.toSeconds(), id).update();
        requested(id, workspace, user);
        classified();
    }

    int classified() {
        return jdbc.sql("""
                UPDATE investigations i SET status = 'CLASSIFIED', expires_at = now() + make_interval(secs => ?), version = version + 1,
                    failure_classification_id = (SELECT f.id FROM failure_classifications f WHERE f.test_run_case_id = i.test_run_case_id AND f.attempt_number = i.attempt_number AND f.status = 'COMPLETED')
                WHERE i.status = 'PENDING_CLASSIFICATION' AND NOT EXISTS (SELECT 1 FROM failure_classifications f WHERE f.test_run_case_id = i.test_run_case_id AND f.status = 'PENDING')""")
                .param(QUEUE_PATIENCE.toSeconds()).update();
    }

    @Transactional
    public Optional<Task> take(LlmGateway ai, Duration patience) {
        return jdbc.sql("""
                UPDATE investigations SET status = 'ANALYSIS_PENDING', expires_at = now() + make_interval(secs => ?), version = version + 1
                WHERE id = (SELECT id FROM investigations WHERE status = 'CLASSIFIED' AND provider = ? AND model = ? AND expires_at > now() ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING *""").params(patience.toSeconds(), ai.provider(), ai.model())
                .query((r, n) -> new Task(uuid(r, "id"), uuid(r, "workspace_id"), uuid(r, "project_id"), uuid(r, "test_run_case_id"), uuid(r, "requested_by"), uuid(r, "correlation_id"))).optional();
    }

    boolean running(UUID id) {
        return jdbc.sql("SELECT status = 'ANALYSIS_PENDING' FROM investigations WHERE id = ?").param(id).query(Boolean.class).single();
    }

    void evidence(UUID id, List<Item> evidence) {
        jdbc.sql("UPDATE investigations SET evidence = ?::jsonb WHERE id = ? AND status = 'ANALYSIS_PENDING'").params(JSON.writeValueAsString(evidence), id).update();
    }

    boolean ready(UUID id, JsonNode analysis) {
        return jdbc.sql("UPDATE investigations SET status = 'READY_FOR_REVIEW', summary = ?, analysis_json = ?::jsonb, completed_at = now(), version = version + 1 WHERE id = ? AND status = 'ANALYSIS_PENDING'")
                .params(analysis.path("summary").asString(), analysis.toString(), id).update() == 1;
    }

    boolean failed(UUID id, String code) {
        return jdbc.sql("UPDATE investigations SET status = 'FAILED', error_code = ?, completed_at = now(), version = version + 1 WHERE id = ? AND status = 'ANALYSIS_PENDING'").params(code, id).update() == 1;
    }

    int endOverdue() {
        return jdbc.sql("""
                UPDATE investigations SET error_code = CASE status WHEN 'ANALYSIS_PENDING' THEN 'INTERRUPTED' ELSE 'NOT_STARTED' END, status = 'FAILED', completed_at = now(), version = version + 1
                WHERE status IN ('PENDING_CLASSIFICATION', 'CLASSIFIED', 'ANALYSIS_PENDING') AND expires_at < now()""").update();
    }

    void reviewed(UUID id, UUID user, boolean confirmed, String category, String conclusion) {
        jdbc.sql("""
                UPDATE investigations SET status = 'REVIEWED', reviewed_by = ?, reviewed_at = now(), cause_confirmed = ?, confirmed_category = ?, conclusion = ?, version = version + 1 WHERE id = ?""")
                .params(user, confirmed, category, conclusion, id).update();
    }

    void dismissed(UUID id, UUID user, String reason) {
        jdbc.sql("UPDATE investigations SET status = 'DISMISSED', reviewed_by = ?, reviewed_at = now(), dismiss_reason = ?, version = version + 1 WHERE id = ?").params(user, reason, id).update();
    }
}
