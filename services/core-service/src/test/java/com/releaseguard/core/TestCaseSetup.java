package com.releaseguard.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.releaseguard.core.Client.Reply;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

abstract class TestCaseSetup extends IntegrationTest {

    private static final String PASSWORD = "synthetic-test-password";
    private static final String HASH = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8().encode(PASSWORD);

    @Value("${local.server.port}")
    int port;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    StringRedisTemplate redis;
    UUID home;
    Client lead;
    String project;
    String env;
    String requirement;
    String snapshot;

    @BeforeEach
    void projectWithRequirementAndDiscovery() {
        redis.delete(redis.keys("login:*"));
        home = workspace();
        lead = member(home, "QA_LEAD");
        var reply = lead.post("/api/v1/projects", Map.of("projectKey", "SHOP", "name", "Shop", "description", "Demo shop",
                "initialEnvironment", Map.of("name", "STAGING", "baseUrl", "http://buggyshop:3001", "allowedRoutePrefixes", List.of("/login", "/cart"),
                        "healthCheckPath", "/health", "browser", "CHROMIUM", "credentialRefs", Map.of("QA_EMAIL", "env:RG_QA_EMAIL", "QA_PASSWORD", "env:RG_QA_PASSWORD"))));
        assertThat(reply.status()).isEqualTo(201);
        project = reply.at("/id");
        env = lead.get("/api/v1/projects/" + project).at("/environments/0/id");
        requirement = requirement("Sign in", "Valid details sign the shopper in.", "Wrong details show a message.");
        snapshot = snapshot("1.0.0+MARKER-LABEL");
    }

    UUID workspace() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces (id, name, slug, timezone, created_at, updated_at) VALUES (?, 'Team', ?, 'UTC', now(), now())", id, id.toString());
        return id;
    }

    Client member(UUID workspace, String role) {
        UUID user = UUID.randomUUID();
        String email = user + "@releaseguard.example";
        jdbc.update("INSERT INTO users (id, email, display_name, password_hash, status, created_at, updated_at) VALUES (?, ?, ?, ?, 'ACTIVE', now(), now())", user, email, role, HASH);
        jdbc.update("INSERT INTO workspace_memberships (id, workspace_id, user_id, role, status, created_at, updated_at) VALUES (gen_random_uuid(), ?, ?, ?, 'ACTIVE', now(), now())", workspace, user, role);
        Client client = new Client(port);
        assertThat(client.login(email, PASSWORD).status()).isEqualTo(200);
        return client;
    }

    String requirement(String title, String... criteria) {
        var made = lead.post("/api/v1/requirements", Map.of("projectId", project, "title", title, "description", "A registered shopper signs in with email and password.",
                "priority", "HIGH", "acceptanceCriteria", List.of(criteria).stream().map(c -> Map.of("description", c)).toList(), "markReady", true));
        assertThat(made.status()).as(made.body().toString()).isEqualTo(201);
        return made.at("/id");
    }

    String snapshot(String buildLabel) {
        UUID task = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO worker_tasks (id, workspace_id, environment_id, type, status, environment_version, build_label, requested_by, correlation_id, created_at, expires_at, completed_at) "
                + "SELECT ?, ?, ?::uuid, 'DISCOVERY', 'SUCCEEDED', 1, ?, user_id, gen_random_uuid(), now(), now(), now() FROM workspace_memberships WHERE workspace_id = ? LIMIT 1",
                task, home, env, buildLabel, home);
        jdbc.update("INSERT INTO discovery_snapshots (id, task_id, part_count, status) VALUES (?, ?, 1, 'SUCCEEDED')", id, task);
        element(id, "EL-1001", "/login", "textbox", "Email", 1);
        element(id, "EL-1002", "/login", "textbox", "Password", 1);
        element(id, "EL-1003", "/login", "button", "Sign in", 1);
        element(id, "EL-1004", "/login", "heading", "Welcome", 1);
        element(id, "EL-1005", "/login", "button", "Add", 2);
        element(id, "EL-2001", "/cart", "textbox", "Coupon code", 1);
        element(id, "EL-2002", "/cart", "button", "Apply", 1);
        element(id, "EL-2003", "/cart", "status", "Total", 1);
        element(id, "EL-9001", "/health", "heading", "HEALTH-REPLY-MARKER", 1);
        return id.toString();
    }

    void element(UUID snapshot, String key, String route, String role, String name, int matches) {
        jdbc.update("INSERT INTO discovered_elements (id, snapshot_id, element_key, route, state_key, role, accessible_name, locator, match_count, verification) "
                + "VALUES (gen_random_uuid(), ?, ?, ?, 'anonymous', ?, ?, ?::jsonb, ?, ?)", snapshot, key, route, role, name,
                "{\"strategy\":\"ROLE\",\"role\":\"%s\",\"value\":\"%s\",\"exact\":true}".formatted(role, name), matches, matches == 1 ? "VERIFIED" : "AMBIGUOUS");
    }

    Map<String, Object> request(String guidance) {
        return Map.of("requirementVersion", 1, "snapshotId", snapshot, "focus", List.of("FUNCTIONAL", "NEGATIVE"), "scenarioCount", "3_TO_5", "additionalGuidance", guidance);
    }

    Reply ask(String guidance) {
        return lead.post("/api/v1/requirements/" + requirement + "/generate-tests", request(guidance));
    }

    Reply job(String id) {
        var job = lead.get("/api/v1/generation-jobs/" + id);
        assertThat(job.status()).as(job.body().toString()).isEqualTo(200);
        return job;
    }

    Reply generated(String guidance) {
        var started = ask(guidance);
        assertThat(started.status()).as(started.body().toString()).isEqualTo(202);
        String id = started.at("/generationJobId");
        assertThat(started.at("/statusUrl")).isEqualTo("/api/v1/generation-jobs/" + id);
        await().atMost(Duration.ofSeconds(40)).until(() -> Set.of("SUCCEEDED", "FAILED", "CANCELLED").contains(job(id).at("/status")));
        return job(id);
    }

    Map<String, Object> step(String action, Object... values) {
        Map<String, Object> step = new HashMap<>(Map.of("action", action));
        for (int i = 0; i < values.length; i += 2) {
            step.put((String) values[i], values[i + 1]);
            if (values[i].equals("elementRef")) {
                step.put("snapshotId", snapshot);
            }
        }
        return step;
    }

    Map<String, Object> signIn(Object... changes) {
        Map<String, Object> test = new HashMap<>(Map.of("title", "Sign in with valid details", "objective", "Check that valid details work.", "testType", "FUNCTIONAL",
                "priority", "HIGH", "criterionIds", List.of("AC-01"), "preconditions", List.of(), "questions", List.of(), "submit", true,
                "steps", new ArrayList<>(List.of(step("NAVIGATE", "relativePath", "/login"), step("FILL", "elementRef", "EL-1001", "valueRef", "QA_EMAIL"),
                        step("FILL", "elementRef", "EL-1002", "valueRef", "QA_PASSWORD"), step("CLICK", "elementRef", "EL-1003"))),
                "expectedAssertions", List.of(step("ASSERT_VISIBLE", "elementRef", "EL-1004", "criterionId", "AC-01"))));
        for (int i = 0; i < changes.length; i += 2) {
            test.put((String) changes[i], changes[i + 1]);
        }
        return test;
    }

    Reply create(Object... changes) {
        var test = signIn(changes);
        test.put("projectId", project);
        test.put("environmentId", env);
        test.putIfAbsent("requirementId", requirement);
        return lead.post("/api/v1/test-cases", test);
    }

    Reply decide(Client person, Reply test, String decision, Object... more) {
        Map<String, Object> body = new HashMap<>(Map.of("version", test.body().at("/summary/version").asLong()));
        for (int i = 0; i < more.length; i += 2) {
            body.put((String) more[i], more[i + 1]);
        }
        return person.post("/api/v1/test-cases/" + test.at("/summary/id") + "/versions/" + test.at("/summary/versionId") + "/" + decision, body);
    }

    Reply testCase(String id) {
        return lead.get("/api/v1/test-cases/" + id);
    }
}
