package com.releaseguard.core.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.releaseguard.core.IntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

class AdministratorRecoveryIT extends IntegrationTest {

    @Autowired
    AdministratorRecovery recovery;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    Passwords passwords;
    @Autowired
    ApplicationContext context;

    private UUID person(String role, String account, String membership) {
        UUID user = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces (id,name,slug,timezone,created_at,updated_at) VALUES (?,'Recovery',?,'UTC',now(),now())",
                workspace, workspace.toString());
        jdbc.update("INSERT INTO users (id,email,display_name,password_hash,status,created_at,updated_at) VALUES (?,?,'R','old',?,now(),now())",
                user, user + "@releaseguard.example", account);
        jdbc.update("INSERT INTO workspace_memberships (id,workspace_id,user_id,role,status,created_at,updated_at) "
                + "VALUES (gen_random_uuid(),?,?,?,?,now(),now())", workspace, user, role, membership);
        return user;
    }

    private String row(UUID user) {
        return jdbc.queryForObject("SELECT users::text FROM users WHERE id = ?", String.class, user);
    }

    private long events() {
        return jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE action = 'ADMINISTRATOR_RECOVERED'", Long.class);
    }

    @Test
    void replacesThePasswordAndRecordsIt() {
        UUID admin = person("ADMIN", "ACTIVE", "ACTIVE");
        String temporary = recovery.recover(" " + (admin + "@releaseguard.example").toUpperCase() + " ");
        var user = jdbc.queryForMap("SELECT * FROM users WHERE id = ?", admin);
        assertThat(passwords.matches(temporary, (String) user.get("password_hash"))).isTrue();
        assertThat(user).containsEntry("status", "INVITED").containsEntry("credential_version", 2);
        var event = jdbc.queryForMap("SELECT a.actor_id, a.after_value::text AS after_value FROM audit_events a "
                + "JOIN workspace_memberships m ON m.id = a.entity_id WHERE m.user_id = ?", admin);
        assertThat(event).containsEntry("actor_id", AdministratorRecovery.OPERATOR);
        assertThat((String) event.get("after_value")).contains("Server command").doesNotContain(temporary);
        assertThat(jdbc.queryForObject("SELECT status FROM users WHERE id = ?", String.class, AdministratorRecovery.OPERATOR))
                .isEqualTo("DISABLED");
    }

    @Test
    void refusesEveryoneElseAndChangesNothing() {
        for (UUID user : new UUID[] {person("QA_LEAD", "ACTIVE", "ACTIVE"), person("ADMIN", "DISABLED", "ACTIVE"),
                person("ADMIN", "ACTIVE", "REVOKED")}) {
            String before = row(user);
            long events = events();
            assertThatThrownBy(() -> recovery.recover(user + "@releaseguard.example")).hasMessageContaining("Nothing was changed");
            assertThat(row(user)).isEqualTo(before);
            assertThat(events()).isEqualTo(events);
        }
        assertThatThrownBy(() -> recovery.recover("nobody@releaseguard.example")).hasMessageContaining("Nothing was changed");
    }

    @Test
    void withoutItsAuditEventThePasswordIsNotChanged() {
        UUID admin = person("ADMIN", "ACTIVE", "ACTIVE");
        String before = row(admin);
        jdbc.execute("ALTER TABLE audit_events ADD CONSTRAINT broken CHECK (action <> 'ADMINISTRATOR_RECOVERED') NOT VALID");
        try {
            assertThatThrownBy(() -> recovery.recover(admin + "@releaseguard.example")).isNotNull();
        } finally {
            jdbc.execute("ALTER TABLE audit_events DROP CONSTRAINT broken");
        }
        assertThat(row(admin)).isEqualTo(before);
    }

    @Test
    void aNormalCoreDoesNotContainTheCommand() {
        assertThat(context.getBeansOfType(RecoveryCommand.class)).isEmpty();
    }
}
