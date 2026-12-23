package com.releaseguard.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers(disabledWithoutDocker = true)
class MigrationIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7");

    @TempDir
    Path folder;
    JdbcClient db;
    DriverManagerDataSource source;

    @BeforeEach
    void emptyDatabase() {
        source = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        db = JdbcClient.create(source);
        db.sql("DROP SCHEMA public CASCADE").update();
        db.sql("CREATE SCHEMA public").update();
    }

    Flyway flyway(String target, String... locations) {
        return Flyway.configure().dataSource(source).locations(locations).target(target).load();
    }

    @Test
    void anInstallationWithDataIsUpgradedStepByStepAndKeepsIt() {
        assertThat(flyway("2", "classpath:db/migration").migrate().migrationsExecuted).isEqualTo(2);
        UUID workspace = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        db.sql("INSERT INTO workspaces (id, name, slug, timezone, created_at, updated_at) VALUES (?, 'Old ✓', 'old', 'UTC', now(), now())").param(workspace).update();
        db.sql("INSERT INTO users (id, email, display_name, password_hash, status, created_at, updated_at) VALUES (?, 'old@releaseguard.example', 'Old', 'x', 'ACTIVE', now(), now())").param(user).update();
        db.sql("INSERT INTO workspace_memberships (id, workspace_id, user_id, role, status, created_at, updated_at) VALUES (gen_random_uuid(), ?, ?, 'ADMIN', 'ACTIVE', now(), now())").params(workspace, user).update();
        List<String> before = people();
        for (String version : List.of("3", "4", "5", "6", "7", "8")) {
            assertThat(flyway(version, "classpath:db/migration").migrate().migrationsExecuted).as("version " + version).isOne();
            assertThat(people()).isEqualTo(before);
        }
        assertThat(flyway("latest", "classpath:db/migration").migrate().migrationsExecuted).isZero();
    }

    @Test
    void aMigrationThatBreaksHalfwayLeavesNothingAndCanBeRepeated() throws Exception {
        flyway("latest", "classpath:db/migration").migrate();
        Path next = folder.resolve("V900__next.sql");
        String location = "filesystem:" + folder;
        Files.writeString(next, "CREATE TABLE halfway (id INT);\nINSERT INTO workspaces (id) VALUES (NULL);\n");
        assertThatThrownBy(() -> flyway("latest", "classpath:db/migration", location).migrate()).isInstanceOf(FlywayException.class);
        assertThat(db.sql("SELECT to_regclass('halfway') IS NULL").query(Boolean.class).single()).isTrue();
        assertThat(db.sql("SELECT count(*) FROM flyway_schema_history").query(Integer.class).single()).isEqualTo(8);
        Files.writeString(next, "CREATE TABLE halfway (id INT);\n");
        assertThat(flyway("latest", "classpath:db/migration", location).migrate().migrationsExecuted).isOne();
    }

    List<String> people() {
        return db.sql("SELECT w.name || u.email || m.role || m.created_at FROM workspace_memberships m JOIN workspaces w ON w.id = m.workspace_id JOIN users u ON u.id = m.user_id")
                .query(String.class).list();
    }
}
