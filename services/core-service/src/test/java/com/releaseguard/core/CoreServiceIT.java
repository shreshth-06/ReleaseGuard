package com.releaseguard.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

class CoreServiceIT extends IntegrationTest {

    @Autowired
    Flyway flyway;
    @Autowired
    JdbcTemplate jdbc;
    @Value("${local.server.port}")
    int port;

    @Test
    void readinessIsUpWithRealDependencies() throws Exception {
        var response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health/readiness")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("UP").doesNotContain("jdbc", "nodes");
    }

    @Test
    void migrationsAreRepeatable() {
        assertThat(flyway.info().applied()).hasSize(8);
        assertThat(flyway.migrate().migrationsExecuted).isZero();
    }

    @Test
    void duplicateProcessedEventsAreRejected() {
        UUID event = UUID.randomUUID();
        String sql = "INSERT INTO processed_events (consumer_name, event_id) VALUES ('test', ?)";
        jdbc.update(sql, event);
        assertThatThrownBy(() -> jdbc.update(sql, event)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void outboxRejectsTopicsOutsideTheConvention() {
        assertThatThrownBy(() -> jdbc.update("INSERT INTO outbox_events "
                + "(id, aggregate_type, aggregate_id, topic, message_key, payload, correlation_id) "
                + "VALUES (?, 'run', ?, 'test.run.requested', 'k', '{}'::jsonb, ?)",
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void historyCannotBeRewrittenEvenWithDirectSql() {
        UUID workspace = jdbc.queryForObject("SELECT id FROM workspaces LIMIT 1", UUID.class);
        UUID user = jdbc.queryForObject("SELECT id FROM users LIMIT 1", UUID.class);
        UUID event = UUID.randomUUID();
        jdbc.update("INSERT INTO audit_events (id, workspace_id, actor_id, entity_type, entity_id, action, "
                + "correlation_id, created_at) VALUES (?, ?, ?, 'TEST', ?, 'TEST', ?, now())",
                event, workspace, user, event, event);
        assertThatThrownBy(() -> jdbc.update("UPDATE audit_events SET action = 'FORGED' WHERE id = ?", event))
                .hasMessageContaining("audit_events rows are permanent");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM audit_events WHERE id = ?", event))
                .hasMessageContaining("audit_events rows are permanent");
    }
}
