package com.releaseguard.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

class SignInAuditIT extends IntegrationTest {

    @Value("${local.server.port}")
    int port;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    StringRedisTemplate redis;

    @BeforeEach
    void start() {
        redis.delete(redis.keys("login:*"));
    }

    private long signIns() {
        return jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE action = 'SIGNED_IN'", Long.class);
    }

    @Test
    void aSignInIsRecordedAndShownToTheAdministrator() {
        long before = signIns();
        Client admin = new Client(port);
        var reply = admin.login(ADMIN, ADMIN_PASSWORD);
        assertThat(reply.status()).isEqualTo(200);
        assertThat(signIns()).isEqualTo(before + reply.body().path("workspaces").size());
        var event = admin.get("/api/v1/audit-events?size=1").body().path("items").path(0);
        assertThat(event.path("action").asString()).isEqualTo("SIGNED_IN");
        assertThat(event.path("entityId").asString()).isEqualTo(reply.body().path("user").path("id").asString());
        assertThat(event.toString()).doesNotContain(ADMIN_PASSWORD);
        admin.get("/api/v1/projects");
        assertThat(signIns()).isEqualTo(before + reply.body().path("workspaces").size());
    }

    @Test
    void refusedAttemptsAreNotRecorded() {
        long before = signIns();
        new Client(port).login(ADMIN, "wrong-password");
        new Client(port).login("nobody@releaseguard.example", "wrong-password");
        assertThat(signIns()).isEqualTo(before);
    }

    @Test
    void everyWorkspaceOfThePersonSeesIt() {
        UUID other = UUID.randomUUID();
        UUID admin = jdbc.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, ADMIN);
        jdbc.update("INSERT INTO workspaces (id,name,slug,timezone,created_at,updated_at) VALUES (?,'Zweite',?,'UTC',now(),now())",
                other, other.toString());
        jdbc.update("INSERT INTO workspace_memberships (id,workspace_id,user_id,role,status,created_at,updated_at) "
                + "VALUES (gen_random_uuid(),?,?,'VIEWER','ACTIVE',now(),now())", other, admin);
        try {
            new Client(port).login(ADMIN, ADMIN_PASSWORD);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE workspace_id = ? AND action = 'SIGNED_IN'",
                    Long.class, other)).isEqualTo(1);
        } finally {
            jdbc.update("DELETE FROM workspace_memberships WHERE workspace_id = ?", other);
        }
    }

    @Test
    void withoutItsEventNobodyIsSignedIn() {
        String before = jdbc.queryForObject("SELECT users::text FROM users WHERE email = ?", String.class, ADMIN);
        jdbc.execute("ALTER TABLE audit_events ADD CONSTRAINT broken CHECK (action <> 'SIGNED_IN') NOT VALID");
        Client client = new Client(port);
        try {
            assertThat(client.post("/api/v1/auth/login", Map.of("email", ADMIN, "password", ADMIN_PASSWORD)).status())
                    .isGreaterThanOrEqualTo(400);
        } finally {
            jdbc.execute("ALTER TABLE audit_events DROP CONSTRAINT broken");
        }
        assertThat(client.cookie("RG_SESSION")).isNull();
        assertThat(client.get("/api/v1/auth/me").status()).isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT users::text FROM users WHERE email = ?", String.class, ADMIN)).isEqualTo(before);
    }
}
