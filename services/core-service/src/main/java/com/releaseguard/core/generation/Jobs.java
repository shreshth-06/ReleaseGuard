package com.releaseguard.core.generation;

import com.releaseguard.core.ai.LlmGateway;
import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.auth.Role;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Repository
class Jobs {

    record Made(UUID id, String displayKey, String title, String status) {
    }

    record Refused(String title, String reason) {
    }

    record View(UUID id, UUID requirementId, String requirementKey, int requirementRevision, UUID snapshotId, String status, String provider,
                String model, boolean simulated, String promptVersion, List<String> focus, String scenarioCount, String requestedBy,
                String errorCode, List<Made> testCases, List<Refused> refused, int calls, Integer inputTokens, Integer outputTokens,
                BigDecimal estimatedCostUsd, Instant createdAt, Instant startedAt, Instant completedAt) {
    }

    record Task(UUID id, UUID workspaceId, UUID requirementId, int requirementVersion, UUID snapshotId, List<String> focus, String scenarioCount,
                String guidance, UUID requestedBy, UUID correlationId) {

        CurrentUser requester() {
            return new CurrentUser(requestedBy, "", "", false, workspaceId, Role.VIEWER);
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String VIEW = """
            SELECT g.*, r.display_key AS requirement_key, u.display_name AS person, a.calls, a.input_tokens, a.output_tokens, a.cost,
                (SELECT coalesce(jsonb_agg(jsonb_build_object('id', c.id, 'displayKey', c.display_key, 'title', v.title, 'status', c.status) ORDER BY c.display_key), '[]')
                 FROM test_cases c JOIN test_case_versions v ON v.test_case_id = c.id AND v.version_number = c.current_version_number
                 WHERE c.generation_job_id = g.id) AS made
            FROM generation_jobs g JOIN requirements r ON r.id = g.requirement_id JOIN users u ON u.id = g.requested_by
            CROSS JOIN LATERAL (SELECT count(*) AS calls, sum(input_tokens)::int AS input_tokens, sum(output_tokens)::int AS output_tokens, sum(estimated_cost_usd) AS cost
                                FROM ai_calls WHERE generation_job_id = g.id) a
            WHERE g.workspace_id = ?""";
    private static final Duration QUEUE_PATIENCE = Duration.ofMinutes(15);

    private final JdbcClient jdbc;

    Jobs(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        var time = row.getObject(column, OffsetDateTime.class);
        return time == null ? null : time.toInstant();
    }

    private static View view(ResultSet r, int n) throws SQLException {
        return new View(r.getObject("id", UUID.class), r.getObject("requirement_id", UUID.class), r.getString("requirement_key"),
                r.getInt("requirement_version"), r.getObject("snapshot_id", UUID.class), r.getString("status"), r.getString("provider"), r.getString("model"),
                r.getBoolean("simulated"), r.getString("prompt_version"), strings(r.getString("focus")), r.getString("scenario_count"), r.getString("person"),
                r.getString("error_code"), List.of(JSON.readValue(r.getString("made"), Made[].class)), List.of(JSON.readValue(r.getString("refused"), Refused[].class)),
                r.getInt("calls"), r.getObject("input_tokens", Integer.class), r.getObject("output_tokens", Integer.class), r.getBigDecimal("cost"),
                instant(r, "created_at"), instant(r, "started_at"), instant(r, "completed_at"));
    }

    private static List<String> strings(String json) {
        return List.of(JSON.readValue(json, String[].class));
    }

    Optional<View> find(UUID workspace, UUID id) {
        return jdbc.sql(VIEW + " AND g.id = ?").params(workspace, id).query(Jobs::view).optional();
    }

    List<View> latest(UUID workspace, UUID requirement) {
        return jdbc.sql(VIEW + " AND g.requirement_id = ? ORDER BY g.created_at DESC LIMIT 10").params(workspace, requirement).query(Jobs::view).list();
    }

    long[] recent(CurrentUser user) {
        jdbc.sql("SELECT id FROM workspaces WHERE id = ? FOR UPDATE").param(user.workspaceId()).query(UUID.class).single();
        return jdbc.sql("""
                SELECT count(*) FILTER (WHERE requested_by = ? AND created_at > now() - interval '1 hour') AS mine, count(*) AS everyone
                FROM generation_jobs WHERE workspace_id = ? AND created_at > now() - interval '1 day'""").params(user.id(), user.workspaceId())
                .query((r, n) -> new long[] {r.getLong("mine"), r.getLong("everyone")}).single();
    }

    void add(UUID id, CurrentUser user, UUID requirement, int revision, UUID snapshot, LlmGateway ai, String promptVersion, List<String> focus,
             String count, String guidance, UUID correlation) {
        jdbc.sql("""
                INSERT INTO generation_jobs (id, workspace_id, requirement_id, requirement_version, snapshot_id, status, provider, model, simulated,
                    prompt_version, focus, scenario_count, guidance, requested_by, correlation_id, expires_at)
                VALUES (?, ?, ?, ?, ?, 'QUEUED', ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, now() + make_interval(secs => ?))""")
                .params(id, user.workspaceId(), requirement, revision, snapshot, ai.provider(), ai.model(), ai.simulated(), promptVersion,
                        JSON.writeValueAsString(focus), count, guidance, user.id(), correlation, QUEUE_PATIENCE.toSeconds()).update();
    }

    @Transactional
    public Optional<Task> take(LlmGateway ai, Duration patience) {
        return jdbc.sql("""
                UPDATE generation_jobs SET status = 'RUNNING', started_at = now(), expires_at = now() + make_interval(secs => ?)
                WHERE id = (SELECT id FROM generation_jobs WHERE status = 'QUEUED' AND provider = ? AND model = ? AND expires_at > now()
                            ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED) RETURNING *""")
                .params(patience.toSeconds(), ai.provider(), ai.model())
                .query((r, n) -> new Task(r.getObject("id", UUID.class), r.getObject("workspace_id", UUID.class), r.getObject("requirement_id", UUID.class),
                        r.getInt("requirement_version"), r.getObject("snapshot_id", UUID.class), strings(r.getString("focus")), r.getString("scenario_count"),
                        r.getString("guidance"), r.getObject("requested_by", UUID.class), r.getObject("correlation_id", UUID.class))).optional();
    }

    boolean running(UUID id) {
        return jdbc.sql("SELECT status = 'RUNNING' FROM generation_jobs WHERE id = ?").param(id).query(Boolean.class).single();
    }

    boolean lockRunning(UUID id) {
        return jdbc.sql("SELECT status = 'RUNNING' FROM generation_jobs WHERE id = ? FOR UPDATE").param(id).query(Boolean.class).single();
    }

    boolean finish(UUID id, String status, String error, List<Refused> refused) {
        return jdbc.sql("UPDATE generation_jobs SET status = ?, error_code = ?, refused = ?::jsonb, completed_at = now() WHERE id = ? AND status IN ('QUEUED', 'RUNNING')")
                .params(status, error, JSON.writeValueAsString(refused), id).update() == 1;
    }

    int endOverdue() {
        return jdbc.sql("""
                UPDATE generation_jobs SET error_code = CASE status WHEN 'QUEUED' THEN 'NOT_STARTED' ELSE 'INTERRUPTED' END, status = 'FAILED', completed_at = now()
                WHERE status IN ('QUEUED', 'RUNNING') AND expires_at < now()""").update();
    }
}
