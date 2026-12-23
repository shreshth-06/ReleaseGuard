package com.releaseguard.core.auth;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class Accounts {

    record SignIn(UUID id, String passwordHash, int credentialVersion, String status) {
    }

    public record Membership(UUID id, String name, Role role) {
    }

    private final JdbcClient jdbc;

    Accounts(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<SignIn> byEmail(String email) {
        return jdbc.sql("SELECT id, password_hash, credential_version, status FROM users WHERE email = ?")
                .param(email).query(SignIn.class).optional();
    }

    Optional<SignIn> byId(UUID id) {
        return jdbc.sql("SELECT id, password_hash, credential_version, status FROM users WHERE id = ?")
                .param(id).query(SignIn.class).optional();
    }

    Optional<CurrentUser> current(UUID userId, UUID workspaceId, int credentialVersion) {
        return jdbc.sql("""
                SELECT u.id, u.email, u.display_name, u.status = 'INVITED' AS must_change_password,
                       m.workspace_id, m.role
                FROM users u JOIN workspace_memberships m ON m.user_id = u.id
                WHERE u.id = ? AND m.workspace_id = ? AND u.credential_version = ?
                  AND u.status IN ('ACTIVE', 'INVITED') AND m.status = 'ACTIVE'""")
                .params(userId, workspaceId, credentialVersion).query(CurrentUser.class).optional();
    }

    public List<Membership> workspaces(UUID userId) {
        return jdbc.sql("""
                SELECT w.id, w.name, m.role FROM workspaces w JOIN workspace_memberships m ON m.workspace_id = w.id
                WHERE m.user_id = ? AND m.status = 'ACTIVE' ORDER BY lower(w.name), w.id""")
                .param(userId).query(Membership.class).list();
    }

    void recordLogin(UUID userId) {
        jdbc.sql("UPDATE users SET last_login_at = now() WHERE id = ?").param(userId).update();
    }

    boolean changePassword(UUID userId, int expectedVersion, String hash) {
        return jdbc.sql("""
                UPDATE users SET password_hash = ?, credential_version = credential_version + 1, status = 'ACTIVE',
                       updated_at = now() WHERE id = ? AND credential_version = ?""")
                .params(hash, userId, expectedVersion).update() == 1;
    }
}
