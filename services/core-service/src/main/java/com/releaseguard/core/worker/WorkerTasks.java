package com.releaseguard.core.worker;

import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.auth.Role;
import com.releaseguard.core.common.ApiException;
import com.releaseguard.core.common.CorrelationIdFilter;
import com.releaseguard.core.messaging.Outbox;
import com.releaseguard.core.messaging.Topics;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class WorkerTasks {

    public record Open(UUID id, UUID workspaceId, UUID environmentId, String type, int environmentVersion, UUID requestedBy) {

        public CurrentUser requester() {
            return new CurrentUser(requestedBy, "", "", false, workspaceId, Role.VIEWER);
        }
    }

    private static final String FIELDS = "id, type, status, diagnostic_code, build_label, environment_version, created_at, completed_at";
    private final JdbcClient jdbc;
    private final Outbox outbox;

    WorkerTasks(JdbcClient jdbc, Outbox outbox) {
        this.jdbc = jdbc;
        this.outbox = outbox;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public WorkerTask start(CurrentUser user, String type, UUID environmentId, int version, Duration patience,
                            Map<String, Object> payload) {
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("""
                    INSERT INTO worker_tasks (id, workspace_id, environment_id, type, status, environment_version, requested_by,
                                              correlation_id, created_at, expires_at)
                    VALUES (?, ?, ?, ?, 'PENDING', ?, ?, ?, now(), now() + make_interval(secs => ?))""")
                    .params(id, user.workspaceId(), environmentId, type, version, user.id(),
                            UUID.fromString(MDC.get(CorrelationIdFilter.KEY)), patience.toSeconds()).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("ALREADY_RUNNING", "This is already running for this environment. Wait for it to finish.");
        }
        Map<String, Object> event = new HashMap<>(payload);
        event.put("taskId", id.toString());
        event.put("type", type);
        outbox.add(user, Topics.WORKER_TASK_REQUESTED, "WORKER_TASK", id, event);
        return jdbc.sql("SELECT " + FIELDS + " FROM worker_tasks WHERE id = ?").param(id).query(WorkerTasks::read).single();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Open> lockOpen(UUID id) {
        return jdbc.sql("""
                SELECT id, workspace_id, environment_id, type, environment_version, requested_by
                FROM worker_tasks WHERE id = ? AND status = 'PENDING' FOR UPDATE""").param(id).query(Open.class).optional();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<Open> lockOverdue() {
        return jdbc.sql("""
                SELECT id, workspace_id, environment_id, type, environment_version, requested_by
                FROM worker_tasks WHERE status = 'PENDING' AND expires_at < now() LIMIT 50 FOR UPDATE SKIP LOCKED""")
                .query(Open.class).list();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void progress(UUID id, String buildLabel, Duration patience) {
        jdbc.sql("UPDATE worker_tasks SET build_label = coalesce(?, build_label), expires_at = now() + make_interval(secs => ?) WHERE id = ?")
                .params(buildLabel, patience.toSeconds(), id).update();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void finish(UUID id, boolean succeeded, String code, String buildLabel) {
        jdbc.sql("""
                UPDATE worker_tasks SET status = ?, diagnostic_code = ?, build_label = coalesce(?, build_label), completed_at = now()
                WHERE id = ?""").params(succeeded ? "SUCCEEDED" : "FAILED", code, buildLabel, id).update();
    }

    public boolean reached(UUID environment, int version) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM worker_tasks WHERE environment_id = ? AND environment_version = ? AND status = 'SUCCEEDED')")
                .params(environment, version).query(Boolean.class).single();
    }

    public Map<UUID, WorkerTask> latestChecks(Collection<UUID> environments) {
        Map<UUID, WorkerTask> found = new HashMap<>();
        if (!environments.isEmpty()) {
            jdbc.sql("SELECT DISTINCT ON (environment_id) environment_id, " + FIELDS + """
                     FROM worker_tasks WHERE type = 'CONNECTION_CHECK' AND environment_id IN (:ids)
                    ORDER BY environment_id, created_at DESC""").param("ids", environments)
                    .query(row -> {
                        found.put(row.getObject("environment_id", UUID.class), read(row, 0));
                    });
        }
        return found;
    }

    private static WorkerTask read(ResultSet row, int number) throws SQLException {
        return new WorkerTask(row.getObject("id", UUID.class), row.getString("type"), row.getString("status"),
                row.getString("diagnostic_code"), row.getString("build_label"), row.getInt("environment_version"),
                instant(row, "created_at"), instant(row, "completed_at"));
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        var time = row.getObject(column, OffsetDateTime.class);
        return time == null ? null : time.toInstant();
    }
}
