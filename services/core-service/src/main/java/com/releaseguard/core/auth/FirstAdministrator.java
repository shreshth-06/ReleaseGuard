package com.releaseguard.core.auth;

import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class FirstAdministrator implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(FirstAdministrator.class);
    private final JdbcClient jdbc;
    private final Passwords passwords;
    private final String email;
    private final String password;

    FirstAdministrator(JdbcClient jdbc, Passwords passwords, @Value("${releaseguard.admin.email}") String email,
                       @Value("${releaseguard.admin.password}") String password) {
        this.jdbc = jdbc;
        this.passwords = passwords;
        this.email = email.strip().toLowerCase(Locale.ROOT);
        this.password = password;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        // Shreshth :: Two instances starting together must not both create one.
        jdbc.sql("SELECT pg_advisory_xact_lock(726431)").query((row, n) -> n).list();
        if (jdbc.sql("SELECT count(*) FROM users").query(Long.class).single() > 0) {
            return;
        }
        if (email.isEmpty()) {
            log.warn("No accounts exist. Set ADMIN_EMAIL and ADMIN_PASSWORD to create the first administrator");
            return;
        }
        if (password.length() < 12) {
            throw new IllegalStateException("ADMIN_PASSWORD needs at least 12 characters. Run infra/init-env.sh");
        }
        UUID workspace = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        jdbc.sql("INSERT INTO workspaces (id, name, slug, timezone, created_at, updated_at) "
                + "VALUES (?, 'My workspace', 'my-workspace', 'UTC', now(), now())").param(workspace).update();
        jdbc.sql("INSERT INTO users (id, email, display_name, password_hash, status, created_at, updated_at) "
                + "VALUES (?, ?, 'Administrator', ?, 'ACTIVE', now(), now())")
                .params(user, email, passwords.hash(password)).update();
        jdbc.sql("INSERT INTO workspace_memberships (id, workspace_id, user_id, role, status, created_at, updated_at) "
                + "VALUES (?, ?, ?, 'ADMIN', 'ACTIVE', now(), now())")
                .params(UUID.randomUUID(), workspace, user).update();
        log.info("Created the first administrator");
    }
}
