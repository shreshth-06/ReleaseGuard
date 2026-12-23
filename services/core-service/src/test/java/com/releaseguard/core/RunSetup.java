package com.releaseguard.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.releaseguard.core.Client.Reply;
import com.releaseguard.core.messaging.EventContracts;
import com.releaseguard.core.messaging.Topics;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

abstract class RunSetup extends TestCaseSetup {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final Map<String, byte[]> STORE = new ConcurrentHashMap<>();
    static final List<String> STORE_AUTH = new java.util.concurrent.CopyOnWriteArrayList<>();
    static final KeyPair KEYS = keys();

    @Autowired
    KafkaTemplate<String, String> kafka;
    @Autowired
    EventContracts contracts;
    String approved;
    String testCaseId;

    static KeyPair keys() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void signingAndStore(DynamicPropertyRegistry registry) throws Exception {
        var file = java.nio.file.Files.createTempFile("rg-test-signing", ".pem");
        file.toFile().deleteOnExit();
        java.nio.file.Files.writeString(file, "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder().encodeToString(KEYS.getPrivate().getEncoded()) + "\n-----END PRIVATE KEY-----\n");
        registry.add("releaseguard.signing-key-file", file::toString);
        registry.add("releaseguard.lease-check-delay", () -> "PT1S");
        registry.add("releaseguard.lost-run-grace", () -> "PT2S");
        registry.add("releaseguard.classification-check-delay", () -> "PT1S");
        var store = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        store.createContext("/", x -> {
            STORE_AUTH.add(x.getRequestHeaders().getFirst("Authorization"));
            byte[] body = STORE.get(x.getRequestURI().getPath());
            x.sendResponseHeaders(body == null ? 404 : 200, body == null ? -1 : body.length);
            if (body != null) {
                x.getResponseBody().write(body);
            }
            x.close();
        });
        store.start();
        registry.add("releaseguard.evidence.endpoint", () -> "http://127.0.0.1:" + store.getAddress().getPort());
        registry.add("releaseguard.evidence.bucket", () -> "evidence");
        registry.add("releaseguard.evidence.access-key", () -> "core-key");
        registry.add("releaseguard.evidence.secret-key", () -> "core-secret");
    }

    @BeforeEach
    void approvedTest() {
        var made = create();
        assertThat(made.status()).as(made.body().toString()).isEqualTo(201);
        var done = decide(lead, made, "approve");
        assertThat(done.status()).as(done.body().toString()).isEqualTo(200);
        approved = done.at("/summary/versionId");
        testCaseId = done.at("/summary/id");
    }

    Map<String, Object> request(Object... changes) {
        Map<String, Object> body = new HashMap<>(Map.of("projectId", project, "environmentId", env, "testCaseVersionIds", List.of(approved)));
        for (int i = 0; i < changes.length; i += 2) {
            body.put((String) changes[i], changes[i + 1]);
        }
        return body;
    }

    Reply start(Client person, Object... changes) {
        person.key = UUID.randomUUID().toString();
        return person.post("/api/v1/test-runs", request(changes));
    }

    String started(Object... changes) {
        var reply = start(lead, changes);
        assertThat(reply.status()).as(reply.body().toString()).isEqualTo(202);
        return reply.at("/runId");
    }

    Reply run(String id) {
        var run = lead.get("/api/v1/test-runs/" + id);
        assertThat(run.status()).as(run.body().toString()).isEqualTo(200);
        return run;
    }

    JsonNode sent(String topic, String run) {
        return JSON.readTree(jdbc.queryForObject("SELECT payload::text FROM outbox_events WHERE topic = ? AND aggregate_id = ?::uuid ORDER BY created_at DESC LIMIT 1", String.class, topic, run));
    }

    Map<String, Object> ids(String run) {
        var p = sent(Topics.EXECUTION_RUN_REQUESTED, run).get("payload");
        return new HashMap<>(Map.of("runId", run, "executionId", p.get("executionId").asString()));
    }

    void tell(String topic, String run, Map<String, Object> payload) {
        tell(topic, run, home, payload);
    }

    void tell(String topic, String run, UUID workspace, Map<String, Object> payload) {
        var all = ids(run);
        all.putAll(payload);
        Map<String, Object> envelope = new HashMap<>(Map.of("eventId", UUID.randomUUID().toString(), "eventType", Topics.eventTypeFor(topic), "schemaVersion", 1, "occurredAt",
                Instant.now().toString(), "producer", "browser-worker", "correlationId", UUID.randomUUID().toString(), "workspaceId", workspace.toString(),
                "idempotencyKey", UUID.randomUUID().toString(), "payload", all));
        envelope.put("causationId", null);
        String event = JSON.writeValueAsString(envelope);
        assertThat(contracts.violations("events/" + topic, event)).isEmpty();
        kafka.send(topic, run, event).join();
        kafka.send(topic, run, event).join();
    }

    void progress(String run, String worker, String kind, Object... more) {
        Map<String, Object> p = new HashMap<>(Map.of("kind", kind, "workerId", worker));
        for (int i = 0; i < more.length; i += 2) {
            p.put((String) more[i], more[i + 1]);
        }
        tell(Topics.EXECUTION_RUN_PROGRESSED, run, p);
    }

    static Map<String, Object> step(int sequence, String status) {
        return Map.of("stepKey", sequence == 5 ? "A1" : "S" + sequence, "sequence", sequence, "action", sequence == 5 ? "ASSERT_VISIBLE" : "CLICK", "status", status,
                "startedAt", Instant.now().toString(), "durationMs", 12, "expectedSummary", "shown", "actualSummary", "seen");
    }

    void test(String run, int attempt, String status, List<Map<String, Object>> artifacts) {
        test(run, approved, attempt, status, artifacts);
    }

    void test(String run, String version, int attempt, String status, List<Map<String, Object>> artifacts) {
        Map<String, Object> p = new HashMap<>(Map.of("testCaseId", testCaseId, "testCaseVersionId", version, "attempt", attempt, "status", status,
                "startedAt", Instant.now().minusSeconds(2).toString(), "completedAt", Instant.now().toString(), "durationMs", 2000, "steps", List.of(step(1, "PASSED"), step(5, status)),
                "artifacts", artifacts, "workerVersion", "0.1.0"));
        if (!status.equals("PASSED")) {
            p.put("failure", Map.of("failedAction", "ASSERT_VISIBLE", "errorType", "NOT_VISIBLE", "errorMessageRedacted", "Try " + attempt + " found nothing", "timeout", false,
                    "networkFailure", false, "httpStatusCounts", Map.of("2xx", 4), "consoleErrorCount", 1, "durationMs", 2000));
        }
        tell(Topics.EXECUTION_TEST_COMPLETED, run, p);
    }

    void completed(String run, String status, int attempts, String code) {
        completed(run, status, attempts, code, "1.0.0+none");
    }

    void completed(String run, String status, int attempts, String code, String build) {
        Map<String, Object> p = new HashMap<>(Map.of("status", status, "startedAt", Instant.now().minusSeconds(3).toString(), "completedAt", Instant.now().toString(), "durationMs", 3000,
                "counts", Map.of("passed", 0, "failed", 0, "error", 0, "skipped", 0, "timedOut", 0, "cancelled", 0), "workerVersion", "0.1.0", "attemptCount", attempts));
        if (build != null) {
            p.put("buildLabel", build);
        }
        if (code != null) {
            p.put("errorCode", code);
        }
        tell(Topics.EXECUTION_RUN_COMPLETED, run, p);
    }

    void awaitStatus(String run, String status) {
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(run(run).at("/summary/status")).isEqualTo(status));
    }

    static Map<String, Object> stored(String key, byte[] content) throws Exception {
        return Map.of("artifactId", UUID.randomUUID().toString(), "type", "SCREENSHOT", "state", "STORED", "scanStatus", "PASSED", "objectKey", key, "contentType", "image/png",
                "sizeBytes", content.length, "sha256", "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)), "stepKey", "A1");
    }

    String failed(String status, String build) {
        String id = started();
        test(id, 1, status, List.of());
        completed(id, "FAILED", 1, null, build);
        await().atMost(Duration.ofSeconds(20)).until(() -> !List.of("QUEUED", "RUNNING").contains(run(id).at("/summary/status")));
        return id;
    }

    String result(String run) {
        return run(run).at("/cases/0/resultId");
    }

    List<JsonNode> questions(String result) {
        return jdbc.queryForList("SELECT payload::text FROM outbox_events WHERE topic = ? AND aggregate_id = ?::uuid ORDER BY created_at", String.class,
                Topics.FAILURE_CLASSIFICATION_REQUESTED, result).stream().map(JSON::readTree).toList();
    }

    Map<String, Object> answer(String result, String category, double score) {
        return new HashMap<>(Map.of("classificationId", UUID.randomUUID().toString(), "resultId", result, "attempt", 1, "category", category, "classificationSource", "ML",
                "modelVersion", "test-model-1", "score", score, "scoreType", "MODEL_CONFIDENCE_NOT_CALIBRATED_PROBABILITY", "isLowConfidence", category.equals("UNKNOWN"), "signals",
                List.of("Error: NOT_VISIBLE"))) {{
            put("featureSummary", Map.of("featureVersion", "features-2", "reason", "SCORE_REACHED_THRESHOLD", "comparablePasses", 2, "comparableFailures", 3));
            put("createdAt", Instant.now().toString());
            put("flakyRisk", Map.of("status", "CALCULATED", "comparableRuns", 5, "riskScore", 0.65));
        }};
    }

    void send(UUID workspace, UUID correlation, Map<String, Object> payload) {
        String topic = Topics.FAILURE_CLASSIFICATION_COMPLETED;
        Map<String, Object> event = new HashMap<>(Map.of("eventId", UUID.randomUUID().toString(), "eventType", Topics.eventTypeFor(topic), "schemaVersion", 1, "occurredAt", Instant.now().toString(),
                "producer", "qa-intelligence", "correlationId", correlation.toString(), "workspaceId", workspace.toString(), "idempotencyKey", UUID.randomUUID().toString(), "payload", payload));
        event.put("causationId", null);
        kafka.send(topic, (String) payload.get("resultId"), JSON.writeValueAsString(event)).join();
        kafka.send(topic, (String) payload.get("resultId"), JSON.writeValueAsString(event)).join();
    }

    Reply awaitClassification(String result, String status) {
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(lead.get("/api/v1/test-results/" + result).at("/classification/status")).isEqualTo(status));
        return lead.get("/api/v1/test-results/" + result);
    }

    static final class Seen {
        String status = "FAILED";
        String errorType = "ASSERTION_MISMATCH";
        String message = "The page shows something else.";
        String expected = "Says “Welcome”";
        String actual = "Good bye";
        boolean timeout;
        boolean networkFailure;
        Map<String, Integer> answers = Map.of("2xx", 4);
        int matches = 1;
        String console = "No console messages.";
        String network = "[{\"method\":\"GET\",\"path\":\"/login\",\"type\":\"document\",\"status\":200,\"durationMs\":40}]";
        String build = "1.0.0+MARKER-LABEL";
        boolean stored = true;
    }

    String ended(Seen seen) throws Exception {
        String id = started();
        String folder = home + "/" + id + "/" + approved + "/1/";
        List<Map<String, Object>> files = new ArrayList<>();
        for (var log : Map.of("CONSOLE_LOG", seen.console, "NETWORK_SUMMARY", seen.network).entrySet()) {
            byte[] content = log.getValue().getBytes(StandardCharsets.UTF_8);
            String name = folder + log.getKey().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
            if (seen.stored) {
                STORE.put("/evidence/" + name, content);
            }
            var file = new HashMap<>(stored(name, content));
            file.remove("stepKey");
            file.put("type", log.getKey());
            file.put("contentType", log.getKey().equals("CONSOLE_LOG") ? "text/plain" : "application/json");
            files.add(file);
        }
        files.sort(java.util.Comparator.comparing(f -> f.get("type").toString()));
        byte[] picture = {1, 2, 3};
        STORE.put("/evidence/" + folder + "failure.png", picture);
        files.add(stored(folder + "failure.png", picture));
        var last = new HashMap<>(step(5, seen.status));
        last.putAll(Map.of("action", "ASSERT_TEXT", "expectedSummary", seen.expected, "actualSummary", seen.actual, "errorType", seen.errorType, "errorMessageRedacted", seen.message));
        tell(Topics.EXECUTION_TEST_COMPLETED, id, new HashMap<>(Map.of("testCaseId", testCaseId, "testCaseVersionId", approved, "attempt", 1, "status", seen.status,
                "startedAt", "2026-12-20T10:00:00Z", "completedAt", "2026-12-20T10:00:02Z", "steps", List.of(step(1, "PASSED"), last), "artifacts", files, "workerVersion", "0.1.0")) {{
                put("durationMs", 2000);
                put("failure", Map.of("failedAction", "ASSERT_TEXT", "errorType", seen.errorType, "errorMessageRedacted", "Step A1: " + seen.message, "timeout", seen.timeout,
                        "networkFailure", seen.networkFailure, "httpStatusCounts", seen.answers, "consoleErrorCount", 0, "durationMs", 2000, "locatorMatchCount", seen.matches));
            }});
        completed(id, "FAILED", 1, null, seen.build);
        await().atMost(Duration.ofSeconds(20)).until(() -> !List.of("QUEUED", "RUNNING").contains(run(id).at("/summary/status")));
        return result(id);
    }

    void suggested(String result, String category, double score) {
        send(home, UUID.randomUUID(), answer(result, category, score));
        awaitClassification(result, "COMPLETED");
    }

    Reply investigation(String id) {
        var reply = lead.get("/api/v1/investigations/" + id);
        assertThat(reply.status()).as(reply.body().toString()).isEqualTo(200);
        return reply;
    }

    Reply asked(Client person, String result) {
        return person.post("/api/v1/test-results/" + result + "/investigation", null);
    }

    Reply investigated(String result) {
        var made = asked(lead, result);
        assertThat(made.status()).as(made.body().toString()).isEqualTo(202);
        return settled(made.at("/id"));
    }

    Reply settled(String id) {
        await().atMost(Duration.ofSeconds(40)).until(() -> List.of("READY_FOR_REVIEW", "FAILED").contains(investigation(id).at("/summary/status")));
        return investigation(id);
    }

    Map<String, Object> bug(Object... changes) {
        Map<String, Object> bug = new HashMap<>(Map.of("title", "Greeting is missing after sign-in", "severity", "HIGH", "priority", "MEDIUM", "observedBehaviour", "The page says good bye.",
                "expectedBehaviour", "The page says welcome.", "reproductionSteps", List.of("Open /login", "Sign in")));
        for (int i = 0; i < changes.length; i += 2) {
            bug.put((String) changes[i], changes[i + 1]);
        }
        return bug;
    }
}
