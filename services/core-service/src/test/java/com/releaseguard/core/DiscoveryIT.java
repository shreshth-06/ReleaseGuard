package com.releaseguard.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.releaseguard.core.discovery.DiscoveryService;
import com.releaseguard.core.messaging.EventContracts;
import com.releaseguard.core.messaging.Topics;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class DiscoveryIT extends IntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PASSWORD = "synthetic-test-password";
    private static final String HASH = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8().encode(PASSWORD);

    @Value("${local.server.port}")
    int port;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    StringRedisTemplate redis;
    @Autowired
    KafkaTemplate<String, String> kafka;
    @Autowired
    DiscoveryService service;
    UUID home;
    Client lead;
    String project;
    String env;

    @BeforeEach
    void setUp() {
        redis.delete(redis.keys("login:*"));
        home = workspace();
        lead = member(home, "QA_LEAD");
        var reply = lead.post("/api/v1/projects", Map.of("projectKey", "SHOP", "name", "Shop", "description", "Demo shop",
                "initialEnvironment", Map.of("name", "QA", "baseUrl", "http://buggyshop:3001", "allowedRoutePrefixes",
                        List.of("/login", "/cart"), "healthCheckPath", "/health", "browser", "CHROMIUM",
                        "credentialRefs", Map.of("QA_EMAIL", "env:RG_QA_EMAIL", "QA_PASSWORD", "env:RG_QA_PASSWORD"))));
        assertThat(reply.status()).isEqualTo(201);
        project = reply.at("/id");
        env = lead.get("/api/v1/projects/" + project).at("/environments/0/id");
    }

    private UUID workspace() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces (id, name, slug, timezone, created_at, updated_at) VALUES (?, 'Team', ?, 'UTC', now(), now())", id, id.toString());
        return id;
    }

    private Client member(UUID workspace, String role) {
        UUID user = UUID.randomUUID();
        String email = user + "@releaseguard.example";
        jdbc.update("INSERT INTO users (id, email, display_name, password_hash, status, created_at, updated_at) VALUES (?, ?, ?, ?, 'ACTIVE', now(), now())", user, email, role, HASH);
        jdbc.update("INSERT INTO workspace_memberships (id, workspace_id, user_id, role, status, created_at, updated_at) VALUES (gen_random_uuid(), ?, ?, ?, 'ACTIVE', now(), now())", workspace, user, role);
        Client client = new Client(port);
        assertThat(client.login(email, PASSWORD).status()).isEqualTo(200);
        return client;
    }

    private JsonNode request(String taskId) {
        Map<String, Object> config = Map.of("bootstrap.servers", KAFKA.getBootstrapServers(), "group.id", UUID.randomUUID().toString(), "auto.offset.reset", "earliest");
        try (var consumer = new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(Topics.WORKER_TASK_REQUESTED));
            for (long end = System.nanoTime() + 20_000_000_000L; System.nanoTime() < end; ) {
                for (var record : consumer.poll(Duration.ofMillis(300))) {
                    if (record.value().contains(taskId)) {
                        assertThat(record.key()).isEqualTo(taskId);
                        assertThat(new EventContracts().violations("events/" + Topics.WORKER_TASK_REQUESTED, record.value())).isEmpty();
                        return JSON.readTree(record.value());
                    }
                }
            }
        }
        throw new AssertionError("No request for " + taskId);
    }

    private String taskOf(String snapshot) {
        return jdbc.queryForObject("SELECT task_id::text FROM discovery_snapshots WHERE id = ?::uuid", String.class, snapshot);
    }

    private static Map<String, Object> result(String task, String type, boolean ok, int part, int count, Object... more) {
        Map<String, Object> payload = new HashMap<>(Map.of("taskId", task, "type", type, "status", ok ? "SUCCEEDED" : "FAILED", "part", part, "partCount", count, "workerId", "test"));
        for (int i = 0; i < more.length; i += 2) {
            payload.put((String) more[i], more[i + 1]);
        }
        return payload;
    }

    private void answer(UUID workspace, Map<String, Object> payload) {
        Map<String, Object> event = new HashMap<>(Map.of("eventId", UUID.randomUUID().toString(), "eventType", "WORKER_TASK_COMPLETED", "schemaVersion", 1,
                "occurredAt", "2026-12-20T12:00:00Z", "producer", "browser-worker", "correlationId", UUID.randomUUID().toString(), "workspaceId", workspace.toString(),
                "idempotencyKey", payload.get("taskId") + ":" + payload.get("part"), "payload", payload));
        event.put("causationId", null);
        kafka.send(Topics.WORKER_TASK_COMPLETED, (String) payload.get("taskId"), JSON.writeValueAsString(event));
    }

    private static Map<String, Object> page(String snapshot, String route, String state, String error, int firstKey, String... names) {
        Map<String, Object> page = new HashMap<>(Map.of("schemaVersion", 1, "snapshotId", snapshot, "route", route, "stateKey", state, "status", error == null ? "SUCCEEDED" : "FAILED",
                "elements", IntStream.range(0, names.length).mapToObj(i -> Map.of("elementKey", "EL-" + (firstKey + i), "route", route, "stateKey", state, "role", "button", "accessibleName", names[i],
                        "locator", Map.of("strategy", "ROLE", "role", "button", "value", names[i], "exact", true), "matchCount", names[i].equals("Add") ? 2 : 1,
                        "verification", names[i].equals("Add") ? "AMBIGUOUS" : "VERIFIED")).toList()));
        if (error != null) {
            page.put("errorCode", error);
        }
        return page;
    }

    private String status(String snapshot) {
        return lead.get("/api/v1/discoveries/" + snapshot).at("/summary/status");
    }

    private String discovered(String... names) {
        String snapshot = lead.post("/api/v1/environments/" + env + "/discoveries", null).at("/summary/id");
        String task = taskOf(snapshot);
        answer(home, result(task, "DISCOVERY", true, 1, 2, "buildLabel", "1.0.0+none", "route", page(snapshot, "/login", "anonymous", null, 1000, names)));
        answer(home, result(task, "DISCOVERY", true, 2, 2, "route", page(snapshot, "/cart", "anonymous", null, 2000)));
        await().atMost(Duration.ofSeconds(20)).until(() -> status(snapshot).equals("SUCCEEDED"));
        return snapshot;
    }

    @Test
    void aFailedCheckBlocksNothingElseAndAGoodOneRepairsIt() {
        var asked = lead.post("/api/v1/environments/" + env + "/connection-check", null);
        assertThat(asked.status()).isEqualTo(202);
        var request = request(asked.at("/id"));
        assertThat(request.at("/payload/environment/baseUrl").asString()).isEqualTo("http://buggyshop:3001");
        assertThat(request.at("/payload/environment/dataRefs/QA_PASSWORD").asString()).isEqualTo("env:RG_QA_PASSWORD");
        assertThat(lead.post("/api/v1/environments/" + env + "/connection-check", null).code()).isEqualTo("ALREADY_RUNNING");

        answer(home, result(asked.at("/id"), "CONNECTION_CHECK", false, 1, 1, "diagnosticCode", "CONNECTION_FAILED"));
        await().atMost(Duration.ofSeconds(20)).until(() -> lead.get("/api/v1/environments/" + env).at("/status").equals("CONNECTION_ERROR"));
        assertThat(lead.get("/api/v1/environments/" + env).at("/lastCheck/diagnosticCode")).isEqualTo("CONNECTION_FAILED");
        assertThat(lead.get("/api/v1/projects/" + project).at("/status")).isEqualTo("CONNECTION_ERROR");
        assertThat(lead.get("/api/v1/projects?status=CONNECTION_ERROR").at("/totalItems")).isEqualTo("1");

        var all = lead.post("/api/v1/projects/" + project + "/connection-check", null);
        answer(home, result(all.at("/0/id"), "CONNECTION_CHECK", true, 1, 1, "buildLabel", "1.0.0+BUG-03"));
        await().atMost(Duration.ofSeconds(20)).until(() -> lead.get("/api/v1/projects/" + project).at("/status").equals("ACTIVE"));
        assertThat(lead.get("/api/v1/environments/" + env).at("/lastCheck/buildLabel")).isEqualTo("1.0.0+BUG-03");
        var event = lead.get("/api/v1/audit-events?projectId=" + project + "&size=1");
        assertThat(event.at("/items/0/action")).isEqualTo("CONNECTION_CHECKED");
        assertThat(event.at("/items/0/actor")).isEqualTo("QA_LEAD");
    }

    @Test
    void aCheckOfOldSettingsDoesNotChangeTheStatus() {
        var asked = lead.post("/api/v1/environments/" + env + "/connection-check", null);
        long version = Long.parseLong(lead.get("/api/v1/environments/" + env).at("/version"));
        assertThat(lead.patch("/api/v1/environments/" + env, Map.of("allowedRoutePrefixes", List.of("/login"), "version", version)).status()).isEqualTo(200);
        answer(home, result(asked.at("/id"), "CONNECTION_CHECK", false, 1, 1, "diagnosticCode", "HTTP_500"));
        await().atMost(Duration.ofSeconds(20)).until(() -> lead.get("/api/v1/environments/" + env).at("/lastCheck/status").equals("FAILED"));
        assertThat(lead.get("/api/v1/environments/" + env).at("/status")).isEqualTo("ACTIVE");
    }

    @Test
    void everyPageIsStoredOnceHoweverOftenItArrives() {
        var started = lead.post("/api/v1/environments/" + env + "/discoveries", null);
        assertThat(started.status()).isEqualTo(202);
        String id = started.at("/summary/id");
        String task = taskOf(id);
        var request = request(task);
        assertThat(request.at("/payload/snapshotId").asString()).isEqualTo(id);
        assertThat(request.at("/payload/journeys")).isEmpty();
        var first = result(task, "DISCOVERY", true, 1, 2, "buildLabel", "1.0.0+none", "route", page(id, "/login", "anonymous", null, 1000, "Sign in", "Add"));
        answer(home, first);
        answer(home, first);
        answer(home, result(task, "DISCOVERY", true, 1, 2, "route", page(id, "/login", "anonymous", null, 1000, "Changed")));
        answer(UUID.randomUUID(), result(task, "DISCOVERY", true, 2, 2, "route", page(id, "/cart", "anonymous", null, 2000, "Wrong")));
        answer(home, result(task, "DISCOVERY", true, 2, 2, "route", page(UUID.randomUUID().toString(), "/cart", "anonymous", null, 2000, "Wrong")));
        answer(home, result(UUID.randomUUID().toString(), "DISCOVERY", true, 2, 2, "route", page(id, "/cart", "anonymous", null, 2000, "Wrong")));
        answer(home, result(task, "DISCOVERY", true, 3, 3, "route", page(id, "/cart", "anonymous", null, 3000, "Wrong")));
        answer(home, result(task, "DISCOVERY", false, 2, 2, "route", page(id, "/cart", "anonymous", "HTTP_500", 2000)));
        await().atMost(Duration.ofSeconds(20)).until(() -> status(id).equals("PARTIAL"));
        answer(home, result(task, "DISCOVERY", true, 2, 2, "route", page(id, "/cart", "anonymous", null, 2000, "Late")));

        var elements = lead.get("/api/v1/discoveries/" + id + "/elements");
        assertThat(elements.at("/totalItems")).isEqualTo("2");
        assertThat(elements.at("/items/0/accessibleName")).isEqualTo("Sign in");
        assertThat(lead.get("/api/v1/discoveries/" + id + "/elements?verification=AMBIGUOUS").at("/items/0/matchCount")).isEqualTo("2");
        assertThat(lead.get("/api/v1/discoveries/" + id + "/elements?q=sign%20IN").at("/totalItems")).isEqualTo("1");
        assertThat(lead.get("/api/v1/discoveries/" + id + "/elements?route=/cart").at("/totalItems")).isEqualTo("0");
        assertThat(lead.get("/api/v1/discoveries/" + id + "/elements?size=301").status()).isEqualTo(400);
        var view = lead.get("/api/v1/discoveries/" + id);
        assertThat(view.at("/pages/1/errorCode")).isEqualTo("HTTP_500");
        assertThat(view.at("/summary/buildLabel")).isEqualTo("1.0.0+none");
        assertThat(view.at("/outdated")).isEqualTo("false");
        long version = Long.parseLong(lead.get("/api/v1/environments/" + env).at("/version"));
        lead.patch("/api/v1/environments/" + env, Map.of("allowedRoutePrefixes", List.of("/login"), "version", version));
        assertThat(lead.get("/api/v1/discoveries/" + id).at("/outdated")).isEqualTo("true");
    }

    @Test
    void aHealthPageIsDroppedEvenWhenTheWorkerSendsIt() {
        String id = lead.post("/api/v1/environments/" + env + "/discoveries", null).at("/summary/id");
        String task = taskOf(id);
        answer(home, result(task, "DISCOVERY", true, 1, 2, "route", page(id, "/health", "anonymous", null, 1000, "BUG-03 is on")));
        answer(home, result(task, "DISCOVERY", true, 2, 2, "route", page(id, "/admin", "anonymous", null, 2000, "Admin")));
        await().atMost(Duration.ofSeconds(20)).until(() -> status(id).equals("FAILED"));
        assertThat(lead.get("/api/v1/discoveries/" + id + "/elements").at("/totalItems")).isEqualTo("0");
        assertThat(lead.get("/api/v1/discoveries/" + id).at("/pages/0/errorCode")).isEqualTo("PAGE_NOT_ALLOWED");
    }

    @Test
    void aWorkerThatNeverAnswersDoesNotBlockTheNextTry() {
        String id = lead.post("/api/v1/environments/" + env + "/discoveries", null).at("/summary/id");
        var check = lead.post("/api/v1/environments/" + env + "/connection-check", null);
        jdbc.update("UPDATE worker_tasks SET expires_at = now() - interval '1 second' WHERE environment_id = ?::uuid", env);
        service.endOverdue();
        assertThat(status(id)).isEqualTo("FAILED");
        assertThat(lead.get("/api/v1/discoveries/" + id).at("/summary/diagnosticCode")).isEqualTo("WORKER_NO_ANSWER");
        var environment = lead.get("/api/v1/environments/" + env);
        assertThat(environment.at("/lastCheck/diagnosticCode")).isEqualTo("WORKER_NO_ANSWER");
        assertThat(environment.at("/status")).as("says nothing about the target").isEqualTo("ACTIVE");
        answer(home, result(check.at("/id"), "CONNECTION_CHECK", false, 1, 1, "diagnosticCode", "LATE"));
        assertThat(lead.post("/api/v1/environments/" + env + "/discoveries", null).status()).isEqualTo(202);
        assertThat(lead.get("/api/v1/environments/" + env).at("/lastCheck/diagnosticCode")).isEqualTo("WORKER_NO_ANSWER");
    }

    @Test
    void onlyTheRightPeopleMayAsk() {
        String id = discovered("Sign in");
        Client engineer = member(home, "QA_ENGINEER");
        Client viewer = member(home, "VIEWER");
        Client stranger = member(workspace(), "ADMIN");
        assertThat(engineer.post("/api/v1/environments/" + env + "/connection-check", null).status()).isEqualTo(403);
        assertThat(engineer.post("/api/v1/projects/" + project + "/connection-check", null).status()).isEqualTo(403);
        for (Client c : List.of(viewer, member(home, "DEVELOPER"))) {
            assertThat(c.post("/api/v1/environments/" + env + "/discoveries", null).status()).isEqualTo(403);
            assertThat(c.post("/api/v1/environments/" + env + "/journeys", journey("a-state", id, "EL-1000")).status()).isEqualTo(403);
            assertThat(c.get("/api/v1/discoveries/" + id + "/elements").status()).isEqualTo(200);
        }
        String journey = engineer.post("/api/v1/environments/" + env + "/journeys", journey("signed-in", id, "EL-1000")).at("/id");
        assertThat(engineer.post("/api/v1/journeys/" + journey + "/approve", Map.of("version", 0)).status()).isEqualTo(403);
        assertThat(engineer.send("DELETE", "/api/v1/journeys/" + journey, null).status()).isEqualTo(403);
        for (String path : List.of("/environments/" + env + "/discoveries", "/environments/" + env + "/journeys", "/discoveries/" + id, "/discoveries/" + id + "/elements")) {
            assertThat(stranger.get("/api/v1" + path).status()).as(path).isEqualTo(404);
        }
        for (String path : List.of("/environments/" + env + "/discoveries", "/environments/" + env + "/connection-check", "/projects/" + project + "/connection-check")) {
            assertThat(stranger.post("/api/v1" + path, null).status()).as(path).isEqualTo(404);
        }
        assertThat(stranger.post("/api/v1/environments/" + env + "/journeys", journey("x-state", id, "EL-1000")).status()).isEqualTo(404);
        assertThat(stranger.post("/api/v1/journeys/" + journey + "/approve", Map.of("version", 0)).status()).isEqualTo(404);
        assertThat(stranger.send("DELETE", "/api/v1/journeys/" + journey, null).status()).isEqualTo(404);
        assertThat(stranger.patch("/api/v1/journeys/" + journey, journey("signed-in", id, "EL-1000")).status()).isEqualTo(404);
    }

    private static Map<String, Object> journey(String state, String snapshot, String key) {
        List<Object> steps = new ArrayList<>(List.of(Map.of("action", "NAVIGATE", "relativePath", "/login"), Map.of("action", "CLICK", "element", Map.of("snapshotId", snapshot, "elementKey", key))));
        return new HashMap<>(Map.of("stateKey", state, "steps", steps));
    }

    @Test
    void onlyApprovedJourneysReachTheWorkerAndAnyChangeNeedsApprovalAgain() {
        String id = discovered("Sign in", "Add", "Password box");
        var saved = lead.post("/api/v1/environments/" + env + "/journeys", journey("signed-in", id, "EL-1000"));
        assertThat(saved.status()).isEqualTo(201);
        assertThat(saved.at("/status")).isEqualTo("DRAFT");
        assertThat(saved.at("/steps/1/locator/value")).isEqualTo("Sign in");
        String path = "/api/v1/journeys/" + saved.at("/id");
        assertThat(lead.post("/api/v1/environments/" + env + "/journeys", journey("signed-in", id, "EL-1000")).code()).isEqualTo("DUPLICATE_STATE");
        assertThat(approvedStates()).isEmpty();
        assertThat(lead.post(path + "/approve", Map.of("version", 7)).code()).isEqualTo("STALE_UPDATE");
        var approved = lead.post(path + "/approve", Map.of("version", 0));
        assertThat(approved.at("/approvedBy")).isEqualTo("QA_LEAD");
        assertThat(approvedStates()).containsExactly("signed-in");
        var change = journey("signed-in", id, "EL-1000");
        change.put("version", 1);
        assertThat(lead.patch(path, change).at("/status")).isEqualTo("DRAFT");
        assertThat(approvedStates()).isEmpty();
        assertThat(lead.send("DELETE", path, null).status()).isEqualTo(204);
        var actions = lead.get("/api/v1/audit-events?entityId=" + env).body().path("items").valueStream().map(e -> e.path("action").asString()).toList();
        assertThat(actions).contains("JOURNEY_CREATED", "JOURNEY_APPROVED", "JOURNEY_CHANGED", "JOURNEY_DELETED", "DISCOVERY_STARTED");
    }

    private List<String> approvedStates() {
        String id = lead.post("/api/v1/environments/" + env + "/discoveries", null).at("/summary/id");
        String task = taskOf(id);
        var states = request(task).at("/payload/journeys").valueStream().map(j -> j.path("stateKey").asString()).toList();
        answer(home, result(task, "DISCOVERY", false, 1, 1, "diagnosticCode", "STOPPED"));
        await().atMost(Duration.ofSeconds(20)).until(() -> status(id).equals("FAILED"));
        return states;
    }

    @Test
    void badStepsAreRefused() {
        String id = discovered("Sign in", "Add", "Password");
        String path = "/api/v1/environments/" + env + "/journeys";
        Map<String, Object> open = Map.of("action", "NAVIGATE", "relativePath", "/login");
        Map<String, Object> password = Map.of("snapshotId", id, "elementKey", "EL-1002");
        List<Map<String, Object>> bad = List.of(Map.of("action", "NAVIGATE", "relativePath", "/health"), Map.of("action", "NAVIGATE", "relativePath", "/admin"),
                Map.of("action", "NAVIGATE", "relativePath", "http://evil.example"), Map.of("action", "NAVIGATE", "relativePath", "/login/../admin"),
                Map.of("action", "EVALUATE"), Map.of("action", "CLICK"), Map.of("action", "CLICK", "element", Map.of("snapshotId", id, "elementKey", "EL-1001")),
                Map.of("action", "CLICK", "element", Map.of("snapshotId", UUID.randomUUID().toString(), "elementKey", "EL-1000")),
                Map.of("action", "FILL", "element", password, "literal", "hunter2-typed"), Map.of("action", "FILL", "element", password, "valueRef", "OTHER"));
        for (var step : bad) {
            var reply = lead.post(path, Map.of("stateKey", "signed-in", "steps", List.of(open, step)));
            assertThat(reply.hasFieldError("steps[1]", "STEP_INVALID")).as(step.toString()).isTrue();
            assertThat(reply.raw().body()).doesNotContain("hunter2");
        }
        assertThat(lead.post(path, Map.of("stateKey", "signed-in", "steps", List.of(Map.of("action", "CLICK")))).hasFieldError("steps[0]", "STEP_INVALID")).isTrue();
        for (String state : List.of("anonymous", "Signed In", "x")) {
            assertThat(lead.post(path, Map.of("stateKey", state, "steps", List.of(open))).status()).as(state).isEqualTo(400);
        }
        var good = lead.post(path, Map.of("stateKey", "signed-in", "steps", List.of(open, Map.of("action", "FILL", "element", password, "valueRef", "QA_PASSWORD"))));
        assertThat(good.at("/steps/1/valueRef")).isEqualTo("QA_PASSWORD");
    }

    @Test
    void disabledAndArchivedTargetsAreLeftAlone() {
        long version = Long.parseLong(lead.get("/api/v1/environments/" + env).at("/version"));
        lead.patch("/api/v1/environments/" + env, Map.of("status", "DISABLED", "version", version));
        assertThat(lead.post("/api/v1/environments/" + env + "/connection-check", null).code()).isEqualTo("ENVIRONMENT_DISABLED");
        assertThat(lead.post("/api/v1/environments/" + env + "/discoveries", null).code()).isEqualTo("ENVIRONMENT_DISABLED");
        assertThat(lead.post("/api/v1/projects/" + project + "/connection-check", null).code()).isEqualTo("ENVIRONMENT_DISABLED");
        lead.post("/api/v1/projects/" + project + "/archive", null);
        assertThat(lead.post("/api/v1/environments/" + env + "/discoveries", null).code()).isEqualTo("PROJECT_ARCHIVED");
    }
}
