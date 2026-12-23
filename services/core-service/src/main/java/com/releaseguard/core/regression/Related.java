package com.releaseguard.core.regression;

import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.common.ApiException;
import com.releaseguard.core.regression.Ranking.Candidate;
import com.releaseguard.core.regression.Ranking.LastResult;
import com.releaseguard.core.regression.Ranking.Ref;
import com.releaseguard.core.regression.Ranking.Source;
import com.releaseguard.core.regression.Ranking.SourceType;
import com.releaseguard.core.regression.Ranking.Stability;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
class Related {

    record ProjectRef(UUID id, String projectKey, String name) {
    }

    record Place(UUID id, String name, String status) {
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Map<SourceType, String> SOURCES = Map.of(
            SourceType.BUG, """
                    SELECT b.id, b.display_key, b.title, b.status, b.project_id, b.test_case_id, b.test_case_version_id AS version_id, b.requirement_id, b.test_run_id AS incident, r.environment_id
                    FROM bug_reports b LEFT JOIN test_runs r ON r.id = b.test_run_id WHERE b.workspace_id = ? AND b.id = ?""",
            SourceType.REQUIREMENT, """
                    SELECT q.id, q.display_key, q.title, q.status, q.project_id, NULL::uuid AS test_case_id, NULL::uuid AS version_id, q.id AS requirement_id, NULL::uuid AS incident, NULL::uuid AS environment_id
                    FROM requirements q JOIN projects p ON p.id = q.project_id WHERE p.workspace_id = ? AND q.id = ?""",
            SourceType.TEST_CASE, """
                    SELECT t.id, t.display_key, v.title, t.status, t.project_id, t.id AS test_case_id, v.id AS version_id, t.requirement_id, v.environment_id,
                        (SELECT c.test_run_id FROM test_run_cases c WHERE c.test_case_id = t.id AND c.status IN ('FAILED', 'TIMED_OUT') ORDER BY c.completed_at DESC LIMIT 1) AS incident
                    FROM test_cases t JOIN projects p ON p.id = t.project_id JOIN LATERAL (SELECT * FROM test_case_versions x WHERE x.test_case_id = t.id
                        ORDER BY (x.status = 'APPROVED') DESC, x.version_number DESC LIMIT 1) v ON true WHERE p.workspace_id = ? AND t.id = ?""");

    private final JdbcClient jdbc;

    Related(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static UUID uuid(ResultSet r, String column) throws SQLException {
        return r.getObject(column, UUID.class);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> criteria(String json) {
        return new TreeMap<>((Map<String, String>) JSON.readValue(json, Map.class));
    }

    private static Set<String> tags(String json) {
        return Set.of(JSON.readValue(json, String[].class));
    }

    Source source(CurrentUser user, SourceType type, UUID id) {
        return jdbc.sql("""
                WITH s AS (%s) SELECT s.*, q.display_key AS requirement_key, q.current_version, coalesce(w.tags, '[]') AS tags,
                    (SELECT coalesce(jsonb_object_agg(a.criterion_key, a.description), '{}') FROM acceptance_criteria a WHERE a.requirement_version_id = w.id) AS current_criteria,
                    (SELECT coalesce(jsonb_object_agg(a.criterion_key, a.description), '{}') FROM test_case_criteria x JOIN acceptance_criteria a ON a.id = x.acceptance_criterion_id
                        WHERE x.test_case_version_id = coalesce(s.version_id, (SELECT v.id FROM test_case_versions v WHERE v.test_case_id = s.test_case_id ORDER BY (v.status = 'APPROVED') DESC, v.version_number DESC LIMIT 1))) AS covered
                FROM s LEFT JOIN requirements q ON q.id = s.requirement_id LEFT JOIN requirement_versions w ON w.requirement_id = q.id AND w.version_number = q.current_version"""
                .formatted(SOURCES.get(type))).params(user.workspaceId(), id)
                .query((r, n) -> new Source(type, uuid(r, "id"), r.getString("display_key"), r.getString("title"), r.getString("status"), uuid(r, "project_id"), uuid(r, "test_case_id"),
                        uuid(r, "requirement_id") == null ? null : new Ref(uuid(r, "requirement_id"), r.getString("requirement_key")), r.getInt("current_version"), criteria(r.getString("current_criteria")),
                        criteria(r.getString("covered")).keySet(), tags(r.getString("tags")), uuid(r, "incident"), uuid(r, "environment_id"))).optional().orElseThrow(ApiException::notFound);
    }

    ProjectRef project(UUID id) {
        return jdbc.sql("SELECT id, project_key, name FROM projects WHERE id = ?").param(id).query(ProjectRef.class).single();
    }

    List<Place> places(UUID project) {
        return jdbc.sql("SELECT id, name, status FROM environments WHERE project_id = ? ORDER BY status <> 'ACTIVE', name").param(project).query(Place.class).list();
    }

    Optional<UUID> placeOfTests(UUID requirement) {
        return jdbc.sql("""
                SELECT v.environment_id FROM test_cases t JOIN test_case_versions v ON v.test_case_id = t.id WHERE t.requirement_id = ? AND v.status = 'APPROVED' AND t.status <> 'ARCHIVED'
                ORDER BY v.approved_at DESC LIMIT 1""").param(requirement).query(UUID.class).optional();
    }

    List<Candidate> candidates(Source source, UUID environment) {
        return jdbc.sql("""
                SELECT t.id, t.display_key, t.status, t.current_version_number, v.id AS version_id, v.version_number, v.title, v.priority, v.test_type, v.status = 'APPROVED' AS approved,
                    v.environment_id, e.name AS environment_name, q.id AS requirement_id, q.display_key AS requirement_key, q.current_version, w.version_number AS revision, coalesce(z.tags, '[]') AS tags,
                    (SELECT coalesce(jsonb_object_agg(a.criterion_key, a.description), '{}') FROM test_case_criteria x JOIN acceptance_criteria a ON a.id = x.acceptance_criterion_id WHERE x.test_case_version_id = v.id) AS criteria,
                    (SELECT r.display_key FROM test_run_cases c JOIN test_runs r ON r.id = c.test_run_id WHERE r.id = CAST(:incident AS uuid) AND c.test_case_id = t.id AND c.status IN ('FAILED', 'TIMED_OUT') LIMIT 1) AS incident_run,
                    (SELECT r.display_key FROM regression_runs g JOIN test_runs r ON r.id = g.test_run_id JOIN test_run_cases c ON c.test_run_id = r.id
                        WHERE g.bug_id = CAST(:bug AS uuid) AND c.test_case_id = t.id AND c.status IN ('FAILED', 'TIMED_OUT') ORDER BY r.queued_at DESC LIMIT 1) AS fix_run,
                    l.result_id, l.run_id, l.run_key, l.result_status, l.build, l.at, h.passed, h.failed, h.other, h.unstable
                FROM test_cases t JOIN LATERAL (SELECT * FROM test_case_versions x WHERE x.test_case_id = t.id ORDER BY (x.status = 'APPROVED') DESC, x.version_number DESC LIMIT 1) v ON true
                JOIN environments e ON e.id = v.environment_id LEFT JOIN requirements q ON q.id = t.requirement_id LEFT JOIN requirement_versions w ON w.id = v.requirement_version_id
                LEFT JOIN requirement_versions z ON z.requirement_id = q.id AND z.version_number = q.current_version
                LEFT JOIN LATERAL (SELECT c.id AS result_id, r.id AS run_id, r.display_key AS run_key, c.status AS result_status, r.target_build_label AS build, c.completed_at AS at
                    FROM test_run_cases c JOIN test_runs r ON r.id = c.test_run_id WHERE c.test_case_id = t.id AND r.environment_id = :environment AND c.status IN ('PASSED', 'FAILED', 'TIMED_OUT', 'ERROR')
                    ORDER BY r.queued_at DESC LIMIT 1) l ON true
                CROSS JOIN LATERAL (WITH last AS (SELECT c.status, c.passed_on_retry, c.test_case_version_id, r.target_build_label FROM test_run_cases c JOIN test_runs r ON r.id = c.test_run_id
                        WHERE c.test_case_id = t.id AND r.environment_id = :environment AND c.status IN ('PASSED', 'FAILED', 'TIMED_OUT', 'ERROR') ORDER BY r.queued_at DESC LIMIT 10)
                    SELECT count(*) FILTER (WHERE status = 'PASSED') AS passed, count(*) FILTER (WHERE status IN ('FAILED', 'TIMED_OUT')) AS failed, count(*) FILTER (WHERE status = 'ERROR') AS other,
                        coalesce(bool_or(passed_on_retry), false) OR EXISTS (SELECT 1 FROM last WHERE target_build_label IS NOT NULL GROUP BY test_case_version_id, target_build_label
                            HAVING bool_or(status = 'PASSED') AND bool_or(status IN ('FAILED', 'TIMED_OUT'))) AS unstable FROM last) h
                WHERE t.project_id = :project ORDER BY t.display_key""")
                .param("incident", source.incident()).param("bug", source.type() == SourceType.BUG ? source.id() : null).param("environment", environment).param("project", source.projectId())
                .query((r, n) -> new Candidate(uuid(r, "id"), uuid(r, "version_id"), r.getString("display_key"), r.getString("title"), r.getInt("version_number"), r.getInt("current_version_number"),
                        r.getString("priority"), r.getString("test_type"), r.getString("status"), r.getBoolean("approved"), uuid(r, "environment_id"), r.getString("environment_name"),
                        uuid(r, "requirement_id") == null ? null : new Ref(uuid(r, "requirement_id"), r.getString("requirement_key")), r.getObject("revision", Integer.class), r.getInt("current_version"),
                        criteria(r.getString("criteria")), tags(r.getString("tags")), r.getString("incident_run"), r.getString("fix_run"),
                        uuid(r, "result_id") == null ? null : new LastResult(uuid(r, "result_id"), uuid(r, "run_id"), r.getString("run_key"), r.getString("result_status"), r.getString("build"),
                                r.getObject("at", OffsetDateTime.class).toInstant()), new Stability(r.getInt("passed"), r.getInt("failed"), r.getInt("other")), r.getBoolean("unstable"))).list();
    }

    void add(UUID run, UUID workspace, Source source, Instant resolvedAt, Map<String, ?> reasons) {
        jdbc.sql("""
                INSERT INTO regression_runs (test_run_id, workspace_id, project_id, source_type, bug_id, bug_resolved_at, requirement_id, test_case_id, reasons) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)""")
                .params(run, workspace, source.projectId(), source.type().name(), source.type() == SourceType.BUG ? source.id() : null, resolvedAt == null ? null : resolvedAt.atOffset(ZoneOffset.UTC),
                        source.type() == SourceType.REQUIREMENT ? source.id() : null, source.type() == SourceType.TEST_CASE ? source.id() : null, JSON.writeValueAsString(reasons)).update();
    }
}
