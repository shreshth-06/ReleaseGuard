package com.releaseguard.core.discovery;

import com.releaseguard.core.common.Paging;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Repository
class Discoveries {

    record Summary(UUID id, UUID environmentId, String status, String diagnosticCode, String buildLabel,
                   int environmentVersion, String requestedBy, Instant createdAt, Instant completedAt,
                   int pageCount, int finishedPages, int elementCount) {
    }

    record PageRow(int part, String route, String stateKey, String status, String errorCode, int elementCount) {
    }

    record Element(UUID id, String elementKey, String route, String stateKey, String role, String accessibleName,
                   String testId, String text, Map<String, Object> locator, int matchCount, String verification) {
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SUMMARY = """
            SELECT s.id, t.environment_id, s.status, t.diagnostic_code, t.build_label, t.environment_version,
                   u.display_name AS requested_by, t.created_at, t.completed_at, s.part_count AS page_count,
                   (SELECT count(*) FROM discovery_pages p WHERE p.snapshot_id = s.id) AS finished_pages,
                   (SELECT coalesce(sum(p.element_count), 0) FROM discovery_pages p WHERE p.snapshot_id = s.id) AS element_count
            FROM discovery_snapshots s JOIN worker_tasks t ON t.id = s.task_id JOIN users u ON u.id = t.requested_by
            WHERE t.workspace_id = ? AND""";

    private final JdbcClient jdbc;

    Discoveries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void create(UUID id, UUID taskId, int parts) {
        jdbc.sql("INSERT INTO discovery_snapshots (id, task_id, part_count, status) VALUES (?, ?, ?, 'PENDING')")
                .params(id, taskId, parts).update();
    }

    List<Summary> ofEnvironment(UUID workspace, UUID environment) {
        return jdbc.sql(SUMMARY + " t.environment_id = ? ORDER BY t.created_at DESC LIMIT 20")
                .params(workspace, environment).query(Summary.class).list();
    }

    Optional<Summary> find(UUID workspace, UUID id) {
        return jdbc.sql(SUMMARY + " s.id = ?").params(workspace, id).query(Summary.class).optional();
    }

    List<PageRow> pages(UUID id) {
        return jdbc.sql("""
                SELECT part, route, state_key, status, error_code, element_count FROM discovery_pages
                WHERE snapshot_id = ? ORDER BY part""").param(id).query(PageRow.class).list();
    }

    record Snapshot(UUID id, int partCount) {
    }

    Snapshot ofTask(UUID taskId) {
        return jdbc.sql("SELECT id, part_count FROM discovery_snapshots WHERE task_id = ?").param(taskId).query(Snapshot.class).single();
    }

    boolean addPage(UUID id, int part, String route, String state, String error, boolean failed, List<JsonNode> elements) {
        int added = jdbc.sql("""
                INSERT INTO discovery_pages (snapshot_id, part, route, state_key, status, error_code, element_count)
                VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (snapshot_id, part) DO NOTHING""")
                .params(id, part, route, state, failed ? "FAILED" : "SUCCEEDED", error, elements.size()).update();
        if (added == 0) {
            return false;
        }
        for (JsonNode e : elements) {
            jdbc.sql("""
                    INSERT INTO discovered_elements (id, snapshot_id, element_key, route, state_key, role, accessible_name,
                                                     test_id, visible_text, locator, match_count, verification)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?)""")
                    .params(UUID.randomUUID(), id, e.get("elementKey").asString(), route, state, e.path("role").asString(null),
                            e.path("accessibleName").asString(null), e.path("testId").asString(null), e.path("text").asString(null),
                            e.has("locator") ? e.get("locator").toString() : null, e.get("matchCount").asInt(),
                            e.get("verification").asString()).update();
        }
        return true;
    }

    boolean finish(UUID id, boolean answered) {
        String status = jdbc.sql("""
                UPDATE discovery_snapshots s SET status = CASE
                    WHEN NOT EXISTS (SELECT 1 FROM discovery_pages p WHERE p.snapshot_id = s.id AND p.status = 'SUCCEEDED') THEN 'FAILED'
                    WHEN ? AND NOT EXISTS (SELECT 1 FROM discovery_pages p WHERE p.snapshot_id = s.id AND p.status = 'FAILED') THEN 'SUCCEEDED'
                    ELSE 'PARTIAL' END
                WHERE id = ? RETURNING status""").params(answered, id).query(String.class).single();
        return !status.equals("FAILED");
    }

    private record Row(UUID id, String elementKey, String route, String stateKey, String role, String accessibleName,
                       String testId, String visibleText, String locator, int matchCount, String verification) {
        @SuppressWarnings("unchecked")
        Element view() {
            return new Element(id, elementKey, route, stateKey, role, accessibleName, testId, visibleText,
                    locator == null ? null : JSON.readValue(locator, Map.class), matchCount, verification);
        }
    }

    Paging.Result<Element> elements(UUID id, String route, String state, String verification, String query, int page, int size) {
        StringBuilder where = new StringBuilder(" FROM discovered_elements WHERE snapshot_id = ?");
        List<Object> values = new ArrayList<>(List.of(id));
        filter(where, values, "route = ?", route);
        filter(where, values, "state_key = ?", state);
        filter(where, values, "verification = ?", verification);
        if (query != null && !query.isBlank()) {
            filter(where, values, "lower(concat_ws(' ', element_key, role, accessible_name, test_id, visible_text)) LIKE ?", Paging.contains(query));
        }
        long total = jdbc.sql("SELECT count(*)" + where).params(values).query(Long.class).single();
        values.add(size);
        values.add((long) page * size);
        var items = jdbc.sql("SELECT *" + where + " ORDER BY length(element_key), element_key LIMIT ? OFFSET ?")
                .params(values).query(Row.class).list().stream().map(Row::view).toList();
        return new Paging.Result<>(items, page, size, total, (int) ((total + size - 1) / size));
    }

    private static void filter(StringBuilder where, List<Object> values, String condition, String value) {
        if (value != null && !value.isBlank()) {
            where.append(" AND ").append(condition);
            values.add(value);
        }
    }

    List<Element> verified(UUID snapshot) {
        return jdbc.sql("SELECT * FROM discovered_elements WHERE snapshot_id = ? AND verification = 'VERIFIED' ORDER BY length(element_key), element_key")
                .param(snapshot).query(Row.class).list().stream().map(Row::view).toList();
    }

    Optional<Element> element(UUID environment, UUID snapshot, String key) {
        return jdbc.sql("""
                SELECT e.* FROM discovered_elements e JOIN discovery_snapshots s ON s.id = e.snapshot_id
                JOIN worker_tasks t ON t.id = s.task_id WHERE t.environment_id = ? AND s.id = ? AND e.element_key = ?""")
                .params(environment, snapshot, key).query(Row.class).optional().map(Row::view);
    }
}
