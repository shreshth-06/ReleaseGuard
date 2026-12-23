package com.releaseguard.core.bug;

import com.releaseguard.core.common.Paging;
import com.releaseguard.core.workspace.People.Person;
import java.sql.ResultSet;
import java.sql.SQLException;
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
import tools.jackson.databind.json.JsonMapper;

@Repository
class Bugs {

    enum Status { OPEN, IN_PROGRESS, RESOLVED, CLOSED }

    enum Level { CRITICAL, HIGH, MEDIUM, LOW }

    record ProjectRef(UUID id, String projectKey, String name) {
    }

    record Ref(UUID id, String displayKey) {
    }

    record TestRef(UUID id, String displayKey, String title, Integer versionNumber) {
    }

    record Row(UUID id, String displayKey, String title, ProjectRef project, String severity, String priority, String status, String fixDecision, Person assignee, TestRef test, String createdBy,
               Instant createdAt, Instant updatedAt, long version) {
    }

    record RequirementRef(UUID id, String displayKey, String title) {
    }

    record Place(String environment, String browser, String buildLabel, Integer configurationVersion) {
    }

    record Investigated(UUID id, String displayKey, boolean causeConfirmed, boolean simulated) {
    }

    record File(UUID id, String type, String fileName, String stepKey) {
    }

    record Change(String from, String to, String by, Instant at, String note) {
    }

    record Note(UUID id, String by, Instant at, String text) {
    }

    record Detail(Row summary, String observedBehaviour, String expectedBehaviour, List<String> reproductionSteps, RequirementRef requirement, Ref run, UUID resultId, Place place,
                  Investigated investigation, List<File> evidence, List<Change> history, List<Note> notes, FixChecks.Fix fix) {
    }

    record Content(String title, String severity, String priority, String observed, String expected, List<String> steps, UUID assignee) {
    }

    record Origin(UUID projectId, String projectKey, UUID requirementId, UUID testCaseId, UUID testCaseVersionId, UUID runId, UUID resultId, UUID investigationId, Place place) {
    }

    record Filter(String q, String status, String severity, String priority, UUID assigneeId, UUID projectId, Instant from, Instant to) {
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String FROM = """
             FROM bug_reports b JOIN projects p ON p.id = b.project_id JOIN users u ON u.id = b.created_by LEFT JOIN users a ON a.id = b.assignee_user_id
            LEFT JOIN test_cases t ON t.id = b.test_case_id LEFT JOIN test_case_versions v ON v.id = b.test_case_version_id
            LEFT JOIN test_case_versions c ON c.test_case_id = t.id AND c.version_number = t.current_version_number WHERE b.workspace_id = ?""";
    private static final String ROW = """
            SELECT b.*, p.project_key, p.name AS project_name, u.display_name AS author, a.display_name AS assignee_name, t.display_key AS test_key,
                coalesce(v.title, c.title) AS test_title, v.version_number,
                (SELECT f.outcome FROM fix_verifications f WHERE f.bug_id = b.id AND f.bug_resolved_at = b.resolved_at ORDER BY f.created_at DESC LIMIT 1) AS fix_decision""" + FROM;

    private final JdbcClient jdbc;

    Bugs(JdbcClient jdbc) {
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
        return new Row(uuid(r, "id"), r.getString("display_key"), r.getString("title"), new ProjectRef(uuid(r, "project_id"), r.getString("project_key"), r.getString("project_name")),
                r.getString("severity"), r.getString("priority"), r.getString("status"), r.getString("fix_decision"), uuid(r, "assignee_user_id") == null ? null : new Person(uuid(r, "assignee_user_id"), r.getString("assignee_name")),
                uuid(r, "test_case_id") == null ? null : new TestRef(uuid(r, "test_case_id"), r.getString("test_key"), r.getString("test_title"), r.getObject("version_number", Integer.class)),
                r.getString("author"), instant(r, "created_at"), instant(r, "updated_at"), r.getLong("version"));
    }

    Optional<Row> find(UUID workspace, UUID id) {
        return jdbc.sql(ROW + " AND b.id = ?").params(workspace, id).query(Bugs::row).optional();
    }

    Optional<Row> lock(UUID workspace, UUID id) {
        jdbc.sql("SELECT id FROM bug_reports WHERE workspace_id = ? AND id = ? FOR UPDATE").params(workspace, id).query(UUID.class).optional();
        return find(workspace, id);
    }

    Detail detail(Row row, FixChecks.Fix fix) {
        var evidence = jdbc.sql("SELECT f.id, f.artifact_type AS type, f.file_name, f.step_key FROM bug_evidence e JOIN artifacts f ON f.id = e.artifact_id WHERE e.bug_id = ? ORDER BY f.created_at, f.id")
                .param(row.id()).query(File.class).list();
        var history = jdbc.sql("""
                SELECT h.old_status AS "from", h.new_status AS "to", u.display_name AS by, h.created_at AS at, h.note FROM bug_status_history h JOIN users u ON u.id = h.actor_id
                WHERE h.bug_id = ? ORDER BY h.created_at, h.id""").param(row.id())
                .query((r, n) -> new Change(r.getString("from"), r.getString("to"), r.getString("by"), instant(r, "at"), r.getString("note"))).list();
        var notes = jdbc.sql("SELECT n.id, u.display_name AS by, n.created_at AS at, n.text FROM bug_notes n JOIN users u ON u.id = n.author_id WHERE n.bug_id = ? ORDER BY n.created_at, n.id")
                .param(row.id()).query((r, n) -> new Note(uuid(r, "id"), r.getString("by"), instant(r, "at"), r.getString("text"))).list();
        return jdbc.sql("""
                SELECT b.*, r.display_key AS run_key, q.id AS requirement_id, q.display_key AS requirement_key, coalesce(w.title, q.title) AS requirement_title,
                    i.display_key AS investigation_key, i.cause_confirmed, i.simulated
                FROM bug_reports b LEFT JOIN test_runs r ON r.id = b.test_run_id LEFT JOIN requirements q ON q.id = b.requirement_id
                LEFT JOIN test_case_versions v ON v.id = b.test_case_version_id LEFT JOIN requirement_versions w ON w.id = v.requirement_version_id
                LEFT JOIN investigations i ON i.id = b.investigation_id WHERE b.id = ?""").param(row.id()).query((r, n) -> {
            String place = r.getString("environment_snapshot");
            return new Detail(row, r.getString("observed_behaviour"), r.getString("expected_behaviour"), List.of(JSON.readValue(r.getString("reproduction_steps"), String[].class)),
                    uuid(r, "requirement_id") == null ? null : new RequirementRef(uuid(r, "requirement_id"), r.getString("requirement_key"), r.getString("requirement_title")),
                    uuid(r, "test_run_id") == null ? null : new Ref(uuid(r, "test_run_id"), r.getString("run_key")), uuid(r, "test_run_case_id"),
                    place == null ? null : JSON.readValue(place, Place.class), uuid(r, "investigation_id") == null ? null
                    : new Investigated(uuid(r, "investigation_id"), r.getString("investigation_key"), r.getBoolean("cause_confirmed"), r.getBoolean("simulated")), evidence, history, notes, fix);
        }).single();
    }

    private static OffsetDateTime time(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private static String where(Filter f, boolean all, List<Object> values) {
        StringBuilder where = new StringBuilder();
        add(where, values, " AND lower(concat_ws(' ', b.display_key, b.title, p.project_key, p.name, t.display_key, v.title, c.title)) LIKE ?", f.q() == null ? null : Paging.contains(f.q()));
        add(where, values, " AND b.status = ?", all ? f.status() : null);
        add(where, values, " AND b.severity = ?", all ? f.severity() : null);
        add(where, values, " AND b.priority = ?", f.priority());
        add(where, values, " AND b.assignee_user_id = ?", f.assigneeId());
        add(where, values, " AND b.project_id = ?", f.projectId());
        add(where, values, " AND b.created_at >= ?", time(f.from()));
        add(where, values, " AND b.created_at < ?", time(f.to()));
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
        return jdbc.sql(ROW + where + " ORDER BY b.updated_at DESC, b.id LIMIT ? OFFSET ?").params(values).query(Bugs::row).list();
    }

    long count(UUID workspace, Filter filter) {
        List<Object> values = new ArrayList<>(List.of(workspace));
        return jdbc.sql("SELECT count(*)" + FROM + where(filter, true, values)).params(values).query(Long.class).single();
    }

    Map<String, Integer> counts(UUID workspace, Filter filter) {
        List<Object> values = new ArrayList<>(List.of(workspace));
        String where = where(filter, false, values);
        return jdbc.sql("""
                SELECT count(*) FILTER (WHERE b.status = 'OPEN') AS open, count(*) FILTER (WHERE b.status = 'IN_PROGRESS') AS progress, count(*) FILTER (WHERE b.status = 'RESOLVED') AS resolved,
                    count(*) FILTER (WHERE b.severity IN ('HIGH', 'CRITICAL') AND b.status IN ('OPEN', 'IN_PROGRESS')) AS severe""" + FROM + where).params(values)
                .query((r, n) -> Map.of("open", r.getInt("open"), "inProgress", r.getInt("progress"), "resolved", r.getInt("resolved"), "highOrCritical", r.getInt("severe"))).single();
    }

    void add(UUID id, UUID workspace, UUID user, Origin o, Content c, List<UUID> evidence) {
        int number = jdbc.sql("UPDATE projects SET last_bug_number = last_bug_number + 1 WHERE id = ? RETURNING last_bug_number").param(o.projectId()).query(Integer.class).single();
        jdbc.sql("""
                INSERT INTO bug_reports (id, display_key, workspace_id, project_id, test_case_id, test_case_version_id, test_run_id, test_run_case_id, investigation_id, requirement_id, title, severity, priority,
                    observed_behaviour, expected_behaviour, reproduction_steps, environment_snapshot, assignee_user_id, created_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, coalesce((SELECT requirement_id FROM test_cases WHERE id = ?), ?), ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?)""")
                .params(id, "%s-BUG-%03d".formatted(o.projectKey(), number), workspace, o.projectId(), o.testCaseId(), o.testCaseVersionId(), o.runId(), o.resultId(), o.investigationId(), o.testCaseId(), o.requirementId(), c.title(),
                        c.severity(), c.priority(), c.observed(), c.expected(), JSON.writeValueAsString(c.steps()), o.place() == null ? null : JSON.writeValueAsString(o.place()), c.assignee(), user).update();
        for (UUID file : evidence) {
            jdbc.sql("INSERT INTO bug_evidence (bug_id, artifact_id) VALUES (?, ?)").params(id, file).update();
        }
        history(id, null, Status.OPEN, user, null);
    }

    private void history(UUID bug, String from, Status to, UUID user, String note) {
        jdbc.sql("INSERT INTO bug_status_history (id, bug_id, old_status, new_status, actor_id, note) VALUES (?, ?, ?, ?, ?, ?)").params(UUID.randomUUID(), bug, from, to.name(), user, note).update();
    }

    void change(UUID id, Content c) {
        jdbc.sql("""
                UPDATE bug_reports SET title = ?, severity = ?, priority = ?, observed_behaviour = ?, expected_behaviour = ?, reproduction_steps = ?::jsonb, assignee_user_id = ?,
                    updated_at = now(), version = version + 1 WHERE id = ?""")
                .params(c.title(), c.severity(), c.priority(), c.observed(), c.expected(), JSON.writeValueAsString(c.steps()), c.assignee(), id).update();
    }

    void move(Row row, Status to, UUID user, String note) {
        jdbc.sql("""
                UPDATE bug_reports SET status = ?, updated_at = now(), version = version + 1, closed_at = CASE WHEN ? = 'CLOSED' THEN now() END,
                    resolved_at = CASE ? WHEN 'RESOLVED' THEN now() WHEN 'CLOSED' THEN resolved_at END WHERE id = ?""").params(to.name(), to.name(), to.name(), row.id()).update();
        history(row.id(), row.status(), to, user, note);
    }

    void note(UUID bug, UUID user, String text) {
        jdbc.sql("INSERT INTO bug_notes (id, bug_id, author_id, text) VALUES (?, ?, ?, ?)").params(UUID.randomUUID(), bug, user, text).update();
        jdbc.sql("UPDATE bug_reports SET updated_at = now() WHERE id = ?").param(bug).update();
    }

    void touch(UUID bug) {
        jdbc.sql("UPDATE bug_reports SET updated_at = now(), version = version + 1 WHERE id = ?").param(bug).update();
    }

    boolean requirementInProject(UUID project, UUID requirement) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM requirements WHERE project_id = ? AND id = ?)").params(project, requirement).query(Boolean.class).single();
    }

    Optional<UUID> testInProject(UUID project, UUID test) {
        return jdbc.sql("SELECT id FROM test_cases WHERE project_id = ? AND id = ?").params(project, test).query(UUID.class).optional();
    }
}
