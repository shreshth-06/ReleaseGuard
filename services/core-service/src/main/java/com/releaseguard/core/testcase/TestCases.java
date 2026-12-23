package com.releaseguard.core.testcase;

import com.releaseguard.core.common.Paging;
import com.releaseguard.core.requirement.Requirements.Criterion;
import com.releaseguard.core.testcase.PlanChecker.Plan;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
class TestCases {

    record ProjectRef(UUID id, String projectKey, String name, String status) {
    }

    record RequirementRef(UUID id, String displayKey, String title, Integer revision, int currentRevision) {
    }

    record Row(UUID id, String displayKey, String title, ProjectRef project, RequirementRef requirement, String testType,
               String priority, String status, int versionNumber, UUID versionId, String source, boolean simulated,
               Instant updatedAt, long version) {
    }

    record Version(UUID id, int versionNumber, Integer requirementRevision, UUID environmentId, String status,
                   Map<String, Object> plan, List<String> questions, String contentHash, String createdBy, Instant createdAt,
                   String reviewedBy, Instant reviewedAt, String reason) {
    }

    record Filter(UUID projectId, UUID environmentId, UUID requirementId, String q, String status, String priority, String testType) {
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String FROM = """
             FROM test_cases c JOIN projects p ON p.id = c.project_id
            JOIN test_case_versions v ON v.test_case_id = c.id AND v.version_number = c.current_version_number
            LEFT JOIN requirements r ON r.id = c.requirement_id
            LEFT JOIN requirement_versions rv ON rv.id = v.requirement_version_id
            LEFT JOIN generation_jobs g ON g.id = c.generation_job_id
            WHERE p.workspace_id = ?""";
    private static final String ROW = """
            SELECT c.id, c.display_key, v.title, p.id AS project_id, p.project_key, p.name AS project_name, p.status AS project_status,
                   r.id AS requirement_id, r.display_key AS requirement_key, r.title AS requirement_title, rv.version_number AS revision,
                   r.current_version, v.test_type, v.priority, c.status, v.version_number, v.id AS version_id, c.created_source,
                   coalesce(g.simulated, false) AS simulated, c.updated_at, c.version""" + FROM;
    private static final String VERSION = """
            SELECT v.*, rv.version_number AS revision, a.display_name AS author, d.display_name AS decider
            FROM test_case_versions v LEFT JOIN requirement_versions rv ON rv.id = v.requirement_version_id
            JOIN users a ON a.id = v.created_by LEFT JOIN users d ON d.id = coalesce(v.approved_by, v.rejected_by)
            WHERE v.test_case_id = ?""";

    private final JdbcClient jdbc;

    TestCases(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        var time = row.getObject(column, OffsetDateTime.class);
        return time == null ? null : time.toInstant();
    }

    private static Row row(ResultSet r, int n) throws SQLException {
        UUID requirement = r.getObject("requirement_id", UUID.class);
        return new Row(r.getObject("id", UUID.class), r.getString("display_key"), r.getString("title"),
                new ProjectRef(r.getObject("project_id", UUID.class), r.getString("project_key"), r.getString("project_name"), r.getString("project_status")),
                requirement == null ? null : new RequirementRef(requirement, r.getString("requirement_key"), r.getString("requirement_title"),
                        r.getObject("revision", Integer.class), r.getInt("current_version")),
                r.getString("test_type"), r.getString("priority"), r.getString("status"), r.getInt("version_number"),
                r.getObject("version_id", UUID.class), r.getString("created_source"), r.getBoolean("simulated"), instant(r, "updated_at"), r.getLong("version"));
    }

    @SuppressWarnings("unchecked")
    private static Version version(ResultSet r, int n) throws SQLException {
        Instant approved = instant(r, "approved_at");
        return new Version(r.getObject("id", UUID.class), r.getInt("version_number"), r.getObject("revision", Integer.class),
                r.getObject("environment_id", UUID.class), r.getString("status"), JSON.readValue(r.getString("plan_json"), Map.class),
                JSON.readValue(r.getString("questions"), List.class), r.getString("content_hash"), r.getString("author"), instant(r, "created_at"),
                r.getString("decider"), approved == null ? instant(r, "rejected_at") : approved, r.getString("rejection_reason"));
    }

    Optional<Row> find(UUID workspace, UUID id) {
        return jdbc.sql(ROW + " AND c.id = ?").params(workspace, id).query(TestCases::row).optional();
    }

    Optional<Row> lock(UUID workspace, UUID id) {
        jdbc.sql("SELECT id FROM test_cases WHERE id = ? FOR UPDATE").param(id).query(UUID.class).optional();
        return find(workspace, id);
    }

    record Approval(UUID testCaseId, int versionNumber, UUID approvedBy, Instant approvedAt) {
    }

    Optional<Approval> approval(UUID workspace, UUID project, UUID version) {
        return jdbc.sql("""
                SELECT c.id, v.version_number, v.approved_by, v.approved_at FROM test_case_versions v JOIN test_cases c ON c.id = v.test_case_id
                JOIN projects p ON p.id = c.project_id WHERE p.workspace_id = ? AND p.id = ? AND v.id = ?""").params(workspace, project, version)
                .query((r, n) -> new Approval(r.getObject("id", UUID.class), r.getInt("version_number"), r.getObject("approved_by", UUID.class), instant(r, "approved_at"))).optional();
    }

    List<Version> versions(UUID testCase) {
        return jdbc.sql(VERSION + " ORDER BY v.version_number DESC").param(testCase).query(TestCases::version).list();
    }

    Version version(UUID testCase, int number) {
        return jdbc.sql(VERSION + " AND v.version_number = ?").params(testCase, number).query(TestCases::version).single();
    }

    List<Row> ofRequirement(UUID workspace, UUID requirement) {
        return jdbc.sql(ROW + " AND c.requirement_id = ? AND c.status <> 'ARCHIVED' ORDER BY c.display_key").params(workspace, requirement)
                .query(TestCases::row).list();
    }

    Paging.Result<Row> list(UUID workspace, Filter f, String order, int page, int size) {
        StringBuilder where = new StringBuilder();
        List<Object> values = new ArrayList<>(List.of(workspace));
        filter(where, values, " AND c.project_id = ?", f.projectId());
        filter(where, values, " AND v.environment_id = ?", f.environmentId());
        filter(where, values, " AND c.requirement_id = ?", f.requirementId());
        filter(where, values, " AND c.status = ?", f.status());
        filter(where, values, " AND v.priority = ?", f.priority());
        filter(where, values, " AND v.test_type = ?", f.testType());
        if (f.status() == null) {
            where.append(" AND c.status <> 'ARCHIVED'");
        }
        if (f.q() != null) {
            filter(where, values, " AND lower(concat_ws(' ', c.display_key, v.title, r.display_key, r.title)) LIKE ?", Paging.contains(f.q()));
        }
        long total = jdbc.sql("SELECT count(*)" + FROM + where).params(values).query(Long.class).single();
        values.add(size);
        values.add((long) page * size);
        var items = jdbc.sql(ROW + where + " ORDER BY " + order + ", c.id LIMIT ? OFFSET ?").params(values).query(TestCases::row).list();
        return new Paging.Result<>(items, page, size, total, (int) ((total + size - 1) / size));
    }

    private static void filter(StringBuilder where, List<Object> values, String condition, Object value) {
        if (value != null) {
            where.append(condition);
            values.add(value);
        }
    }

    UUID add(UUID project, String projectKey, UUID requirement, UUID job, String status, UUID author) {
        int number = jdbc.sql("UPDATE projects SET last_test_case_number = last_test_case_number + 1 WHERE id = ? RETURNING last_test_case_number")
                .param(project).query(Integer.class).single();
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO test_cases (id, project_id, requirement_id, generation_job_id, display_key, current_version_number, status, created_source, created_by)
                VALUES (?, ?, ?, ?, ?, 1, ?, ?, ?)""")
                .params(id, project, requirement, job, "%s-TC-%03d".formatted(projectKey, number), status, job == null ? "MANUAL" : "AI", author).update();
        return id;
    }

    void addVersion(UUID testCase, int number, UUID requirementVersion, UUID environment, Plan plan, String status, List<Criterion> criteria, UUID author) {
        UUID id = UUID.randomUUID();
        var json = plan.json();
        jdbc.sql("""
                INSERT INTO test_case_versions (id, test_case_id, version_number, requirement_version_id, environment_id, title, objective, test_type,
                    priority, preconditions, data_requirements, plan_schema_version, plan_json, questions, status, content_hash, fingerprint, created_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, 1, ?::jsonb, ?::jsonb, ?, ?, ?, ?)""")
                .params(id, testCase, number, requirementVersion, environment, json.get("title"), json.get("objective"), json.get("testType"),
                        json.get("priority"), write(json.get("preconditions")), write(json.get("dataRequirements")), write(json), write(plan.questions()),
                        status, plan.hash(), plan.fingerprint(), author).update();
        List<?> named = (List<?>) json.get("criterionIds");
        for (Criterion criterion : criteria) {
            if (named.contains(criterion.key())) {
                jdbc.sql("INSERT INTO test_case_criteria (test_case_version_id, acceptance_criterion_id) VALUES (?, ?)").params(id, criterion.id()).update();
            }
        }
        int sequence = 0;
        for (String list : List.of("steps", "expectedAssertions")) {
            for (Object item : (List<?>) json.get(list)) {
                Map<?, ?> step = (Map<?, ?>) item;
                jdbc.sql("INSERT INTO test_steps (id, test_case_version_id, step_key, sequence_no, action_type, step_json) VALUES (?, ?, ?, ?, ?, ?::jsonb)")
                        .params(UUID.randomUUID(), id, step.get("stepKey"), ++sequence, step.get("action"), write(step)).update();
            }
        }
    }

    void decide(UUID version, String status, UUID person, String reason) {
        String kind = status.equals("APPROVED") ? "approved" : "rejected";
        jdbc.sql("UPDATE test_case_versions SET status = ?, " + kind + "_by = ?, " + kind + "_at = now(), rejection_reason = ? WHERE id = ?")
                .params(status, person, reason, version).update();
    }

    void setVersionStatus(UUID version, String status) {
        jdbc.sql("UPDATE test_case_versions SET status = ? WHERE id = ?").params(status, version).update();
    }

    void setStatus(UUID testCase, String status, int versionNumber) {
        jdbc.sql("""
                UPDATE test_cases SET status = ?, current_version_number = ?, updated_at = now(), version = version + 1,
                    archived_at = CASE WHEN ? = 'ARCHIVED' THEN now() END WHERE id = ?""").params(status, versionNumber, status, testCase).update();
    }

    Optional<String> same(UUID requirement, String fingerprint) {
        return jdbc.sql("""
                SELECT c.display_key FROM test_cases c JOIN test_case_versions v ON v.test_case_id = c.id AND v.version_number = c.current_version_number
                WHERE c.requirement_id = ? AND v.fingerprint = ? AND c.status <> 'ARCHIVED' ORDER BY c.display_key LIMIT 1""")
                .params(requirement, fingerprint).query(String.class).optional();
    }

    record Covered(String key, String description, int tests, int approved) {
    }

    List<Covered> coverage(UUID requirementVersion) {
        return jdbc.sql("""
                SELECT a.criterion_key AS key, a.description, count(c.id) AS tests, count(c.id) FILTER (WHERE c.status = 'APPROVED') AS approved
                FROM acceptance_criteria a LEFT JOIN test_case_criteria l ON l.acceptance_criterion_id = a.id
                LEFT JOIN test_case_versions v ON v.id = l.test_case_version_id
                LEFT JOIN test_cases c ON c.id = v.test_case_id AND c.current_version_number = v.version_number AND c.status NOT IN ('ARCHIVED', 'REJECTED')
                WHERE a.requirement_version_id = ? GROUP BY a.id ORDER BY a.sequence_no""").param(requirementVersion).query(Covered.class).list();
    }

    private static String write(Object value) {
        return JSON.writeValueAsString(value);
    }
}
