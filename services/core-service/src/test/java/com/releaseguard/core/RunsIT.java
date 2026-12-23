package com.releaseguard.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.releaseguard.core.messaging.Topics;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.Signature;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class RunsIT extends RunSetup {

    @Test
    void anApprovedTestIsSignedSentAndItsResultsAreShown() throws Exception {
        lead.key = "the-same-key-twice";
        var accepted = lead.post("/api/v1/test-runs", request("runNote", "Check the fix", "retryCount", 2));
        assertThat(accepted.status()).as(accepted.body().toString()).isEqualTo(202);
        String id = accepted.at("/runId");
        assertThat(accepted.at("/status")).isEqualTo("QUEUED");
        assertThat(accepted.at("/displayKey")).isEqualTo("SHOP-RUN-001");
        assertThat(run(id).at("/summary/startedAt")).isEmpty();
        assertThat(lead.post("/api/v1/test-runs", request("runNote", "Check the fix", "retryCount", 2)).at("/runId")).isEqualTo(id);
        assertThat(lead.post("/api/v1/test-runs", request("runNote", "Other")).code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM test_runs WHERE workspace_id = ?", Integer.class, home)).isEqualTo(1);

        var event = sent(Topics.EXECUTION_RUN_REQUESTED, id);
        assertThat(verifies(event)).isTrue();
        assertThat(event.toString()).contains("env:RG_QA_PASSWORD");
        var changed = JSON.readTree(event.toString().replace("/login", "/cart"));
        assertThat(verifies(changed)).isFalse();

        progress(id, "worker-a", "STARTED");
        awaitStatus(id, "RUNNING");
        progress(id, "worker-a", "STEP_COMPLETED", "testCaseVersionId", approved, "attempt", 1, "step", step(1, "PASSED"));
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(run(id).at("/cases/0/status")).isEqualTo("RUNNING"));
        String result = run(id).at("/cases/0/resultId");
        assertThat(lead.get("/api/v1/test-results/" + result + "/steps").body()).hasSize(1);
        progress(id, "worker-b", "STEP_COMPLETED", "testCaseVersionId", approved, "attempt", 1, "step", step(2, "FAILED"));
        test(id, 1, "FAILED", List.of());
        test(id, 2, "PASSED", List.of());
        completed(id, "PASSED", 2, null);
        awaitStatus(id, "PASSED");

        var done = run(id);
        assertThat(done.at("/cases/0/passedOnRetry")).isEqualTo("true");
        assertThat(done.at("/cases/0/failureSummary")).isEqualTo("Try 1 found nothing");
        assertThat(done.at("/buildLabel")).isEqualTo("1.0.0+none");
        var details = lead.get("/api/v1/test-results/" + result);
        assertThat(details.body().at("/attempts")).hasSize(2);
        assertThat(details.at("/attempts/0/status")).isEqualTo("FAILED");
        assertThat(details.at("/attempts/0/signals/consoleErrorCount")).isEqualTo("1");
        var steps = lead.get("/api/v1/test-results/" + result + "/steps");
        assertThat(steps.body()).hasSize(4);
        assertThat(steps.at("/1/locator")).isEqualTo("heading “Welcome”");
        assertThat(lead.get("/api/v1/projects/" + project).at("/latestRun/displayKey")).isEqualTo("SHOP-RUN-001");

        test(id, 3, "FAILED", List.of());
        completed(id, "FAILED", 3, null);
        Thread.sleep(1500);
        assertThat(run(id).body()).isEqualTo(done.body());
        for (String table : List.of("test_runs SET run_note = 'x' WHERE id", "test_case_attempts SET status = 'PASSED' WHERE test_run_case_id IN (SELECT id FROM test_run_cases WHERE test_run_id")) {
            assertThatThrownBy(() -> jdbc.update("UPDATE " + table + " = ?::uuid" + (table.contains("(") ? ")" : ""), id)).hasMessageContaining("permanent");
        }
    }

    @SuppressWarnings("unchecked")
    private static boolean verifies(JsonNode event) throws Exception {
        Map<String, Object> map = JSON.readValue(event.toString(), Map.class);
        var signature = (Map<String, Object>) ((Map<String, Object>) map.get("payload")).remove("signature");
        Signature check = Signature.getInstance("Ed25519");
        check.initVerify(KEYS.getPublic());
        check.update(JSON.writeValueAsString(sorted(map)).getBytes(StandardCharsets.UTF_8));
        return check.verify(Base64.getDecoder().decode((String) signature.get("value")));
    }

    private static Object sorted(Object value) {
        if (value instanceof Map<?, ?> map) {
            var copy = new TreeMap<String, Object>();
            map.forEach((k, v) -> copy.put((String) k, sorted(v)));
            return copy;
        }
        return value instanceof List<?> list ? list.stream().map(RunsIT::sorted).toList() : value;
    }

    @Test
    void onlyApprovedTestsOfAReachedEnvironmentRun() {
        var waiting = create("title", "Not approved yet", "objective", "Waits for a decision.");
        var refused = start(lead, "testCaseVersionIds", List.of(approved, waiting.at("/summary/versionId"), UUID.randomUUID()));
        assertThat(refused.status()).isEqualTo(422);
        assertThat(refused.hasFieldError("testCaseVersionIds[1]", "NOT_APPROVED")).isTrue();
        assertThat(refused.hasFieldError("testCaseVersionIds[2]", "NOT_FOUND")).isTrue();
        decide(lead, waiting, "reject", "reason", "Not needed any more.");
        assertThat(start(lead, "testCaseVersionIds", List.of(waiting.at("/summary/versionId"))).hasFieldError("testCaseVersionIds[0]", "NOT_APPROVED")).isTrue();

        assertThat(start(lead, "retryCount", 3, "stepTimeoutSeconds", 61, "overallTimeoutSeconds", 59, "browser", "FIREFOX", "executionMode", "PARALLEL", "runNote", "x".repeat(501),
                "testCaseVersionIds", List.of(approved, approved)).body().path("fieldErrors")).hasSize(7);
        assertThat(start(lead, "unknown", 1).status()).isEqualTo(400);
        lead.key = null;
        assertThat(lead.post("/api/v1/test-runs", request()).code()).isEqualTo("IDEMPOTENCY_KEY_REQUIRED");

        for (String role : List.of("DEVELOPER", "QA_ENGINEER", "ADMIN")) {
            assertThat(start(member(home, role)).status()).as(role).isEqualTo(202);
        }
        Client viewer = member(home, "VIEWER");
        assertThat(start(viewer).status()).isEqualTo(403);
        String id = started();
        assertThat(viewer.get("/api/v1/test-runs/" + id).status()).isEqualTo(200);
        assertThat(viewer.get("/api/v1/test-runs/" + id).body().toString()).doesNotContain("buggyshop:3001");
        assertThat(viewer.post("/api/v1/test-runs/" + id + "/cancel", null).status()).isEqualTo(403);
        Client stranger = member(workspace(), "ADMIN");
        assertThat(start(stranger).status()).isEqualTo(404);
        String result = run(id).at("/cases/0/resultId");
        for (String path : List.of("test-runs/" + id, "test-runs/" + id + "/events", "test-results/" + result, "test-results/" + result + "/steps")) {
            assertThat(stranger.get("/api/v1/" + path).status()).as(path).isEqualTo(404);
        }
        stranger.key = UUID.randomUUID().toString();
        assertThat(stranger.post("/api/v1/test-runs/" + id + "/cancel", null).status()).isEqualTo(404);
        assertThat(stranger.post("/api/v1/test-runs/" + id + "/rerun", null).status()).isEqualTo(404);
        assertThat(stranger.get("/api/v1/test-runs").body().path("items")).isEmpty();

        var e = lead.get("/api/v1/environments/" + env);
        assertThat(lead.patch("/api/v1/environments/" + env, Map.of("allowedRoutePrefixes", List.of("/login"), "version", e.body().at("/version").asLong())).status()).isEqualTo(200);
        assertThat(start(lead).code()).isEqualTo("ENVIRONMENT_NOT_CONNECTED");
        jdbc.update("UPDATE worker_tasks SET environment_version = 2 WHERE environment_id = ?::uuid", env);
        assertThat(start(lead).status()).isEqualTo(202);
        jdbc.update("UPDATE environments SET status = 'CONNECTION_ERROR' WHERE id = ?::uuid", env);
        assertThat(start(lead).code()).isEqualTo("ENVIRONMENT_NOT_CONNECTED");
        jdbc.update("UPDATE environments SET status = 'DISABLED' WHERE id = ?::uuid", env);
        assertThat(start(lead).code()).isEqualTo("ENVIRONMENT_DISABLED");
        assertThat(lead.post("/api/v1/projects/" + project + "/archive", null).status()).isEqualTo(200);
        assertThat(start(lead).code()).isEqualTo("PROJECT_ARCHIVED");
    }

    @Test
    void simultaneousRequestsWithOneKeyMakeOneRun() throws Exception {
        lead.key = "one-key-many-clicks";
        try (var pool = Executors.newFixedThreadPool(6)) {
            List<Callable<String>> clicks = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                clicks.add(() -> lead.post("/api/v1/test-runs", request()).at("/runId"));
            }
            var ids = pool.invokeAll(clicks).stream().map(f -> f.resultNow()).distinct().toList();
            assertThat(ids).hasSize(1).doesNotContain("");
        }
    }

    @Test
    void aRunCanBeCancelledBeforeAndWhileItRuns() {
        String queued = started();
        assertThat(lead.post("/api/v1/test-runs/" + queued + "/cancel", null).at("/summary/status")).isEqualTo("CANCELLED");
        assertThat(run(queued).at("/cases/0/status")).isEqualTo("CANCELLED");
        assertThat(sent(Topics.EXECUTION_CANCELLATION_REQUESTED, queued).at("/payload/signature/alg").asString()).isEqualTo("Ed25519");
        assertThat(lead.post("/api/v1/test-runs/" + queued + "/cancel", null).code()).isEqualTo("INVALID_TRANSITION");
        progress(queued, "worker-a", "STARTED");
        await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE topic = ? AND aggregate_id = ?::uuid", Integer.class,
                Topics.EXECUTION_CANCELLATION_REQUESTED, queued) >= 2);
        assertThat(run(queued).at("/summary/status")).isEqualTo("CANCELLED");

        var second = create("title", "Second test", "objective", "Runs after the first one.");
        String other = decide(lead, second, "approve").at("/summary/versionId");
        String id = started("testCaseVersionIds", List.of(approved, other));
        progress(id, "worker-a", "STARTED");
        test(id, 1, "PASSED", List.of());
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(run(id).at("/cases/0/status")).isEqualTo("PASSED"));
        var asked = lead.post("/api/v1/test-runs/" + id + "/cancel", null);
        assertThat(asked.at("/summary/status")).isEqualTo("RUNNING");
        assertThat(asked.at("/summary/cancelRequested")).isEqualTo("true");
        completed(id, "CANCELLED", 1, null);
        awaitStatus(id, "CANCELLED");
        assertThat(run(id).at("/cases/0/status")).isEqualTo("PASSED");
        assertThat(run(id).at("/cases/1/status")).isEqualTo("CANCELLED");
        assertThat(lead.get("/api/v1/audit-events?entityId=" + id).body().toString()).contains("TEST_RUN_REQUESTED", "TEST_RUN_CANCELLED");

        lead.key = UUID.randomUUID().toString();
        var again = lead.post("/api/v1/test-runs/" + id + "/rerun", null);
        assertThat(again.status()).as(again.body().toString()).isEqualTo(202);
        assertThat(run(again.at("/runId")).at("/summary/rerunOf/id")).isEqualTo(id);
        assertThat(run(again.at("/runId")).body().path("cases")).hasSize(2);
        lead.key = UUID.randomUUID().toString();
        assertThat(lead.post("/api/v1/test-runs/" + again.at("/runId") + "/rerun", null).code()).isEqualTo("INVALID_TRANSITION");
    }

    @Test
    void aSilentWorkerEndsTheRunAsErrorAndInfrastructureIsNeverAFailedTest() {
        String lost = started();
        progress(lost, "worker-a", "STARTED");
        awaitStatus(lost, "RUNNING");
        jdbc.update("UPDATE test_runs SET lease_expires_at = now() - interval '1 second' WHERE id = ?::uuid", lost);
        awaitStatus(lost, "ERROR");
        assertThat(run(lost).at("/summary/errorCode")).isEqualTo("WORKER_LOST");
        assertThat(run(lost).at("/cases/0/status")).isEqualTo("SKIPPED");
        test(lost, 1, "PASSED", List.of());
        completed(lost, "PASSED", 1, null);

        String broken = started();
        completed(broken, "ERROR", 0, "CONNECTION_FAILED");
        awaitStatus(broken, "ERROR");
        assertThat(run(broken).at("/summary/errorCode")).isEqualTo("CONNECTION_FAILED");
        assertThat(run(lost).at("/summary/status")).isEqualTo("ERROR");

        String mixed = started();
        completed(mixed, "PASSED", 1, null);
        awaitStatus(mixed, "RUNNING");
        test(mixed, 1, "TIMED_OUT", List.of());
        awaitStatus(mixed, "FAILED");

    }

    @Test
    void aRunWhoseRequestWasLostEndsButOneThatWaitsStaysQueued() throws Exception {
        String lost = started();
        String going = started();
        awaitSent(lost, going);
        progress(going, "worker-a", "STARTED");
        awaitStatus(going, "RUNNING");
        Thread.sleep(3500);
        assertThat(run(lost).at("/summary/status")).as("nobody has read it yet").isEqualTo("QUEUED");

        workerHasRead();
        awaitStatus(lost, "ERROR");
        assertThat(run(lost).at("/summary/errorCode")).isEqualTo("REQUEST_LOST");
        assertThat(run(lost).at("/cases/0/status")).isEqualTo("SKIPPED");
        assertThat(sent(Topics.EXECUTION_CANCELLATION_REQUESTED, lost).at("/payload/signature/alg").asString()).isEqualTo("Ed25519");
        assertThat(run(going).at("/summary/status")).isEqualTo("RUNNING");

        String waiting = started();
        awaitSent(waiting);
        Thread.sleep(3500);
        assertThat(run(waiting).at("/summary/status")).isEqualTo("QUEUED");
        workerHasRead();
        progress(waiting, "worker-a", "STARTED");
        awaitStatus(waiting, "RUNNING");
        Thread.sleep(3500);
        assertThat(run(waiting).at("/summary/status")).isEqualTo("RUNNING");
        progress(lost, "worker-a", "STARTED");
        Thread.sleep(1000);
        assertThat(run(lost).at("/summary/status")).isEqualTo("ERROR");
    }

    @Test
    void aRunThatNobodyFetchedForADayEnds() {
        String old = started();
        String young = started();
        for (var age : Map.of(old, "25 hours", young, "23 hours").entrySet()) {
            jdbc.execute("BEGIN; ALTER TABLE test_runs DISABLE TRIGGER test_run_is_permanent; UPDATE test_runs SET queued_at = now() - interval '" + age.getValue() + "' WHERE id = '" + age.getKey()
                    + "'; ALTER TABLE test_runs ENABLE TRIGGER test_run_is_permanent; COMMIT");
        }
        awaitStatus(old, "ERROR");
        assertThat(run(old).at("/summary/errorCode")).isEqualTo("RUN_EXPIRED");
        assertThat(run(young).at("/summary/status")).isEqualTo("QUEUED");
    }

    private void awaitSent(String... runs) {
        for (String run : runs) {
            await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE aggregate_id = ?::uuid AND published_at IS NULL", Integer.class, run) == 0);
        }
    }

    private static void workerHasRead() throws Exception {
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            Map<TopicPartition, OffsetSpec> latest = new HashMap<>();
            admin.describeTopics(List.of(Topics.EXECUTION_RUN_REQUESTED)).allTopicNames().get().get(Topics.EXECUTION_RUN_REQUESTED).partitions()
                    .forEach(p -> latest.put(new TopicPartition(Topics.EXECUTION_RUN_REQUESTED, p.partition()), OffsetSpec.latest()));
            Map<TopicPartition, OffsetAndMetadata> read = new HashMap<>();
            admin.listOffsets(latest).all().get().forEach((p, end) -> read.put(p, new OffsetAndMetadata(end.offset())));
            admin.alterConsumerGroupOffsets("rg.browser-worker.execution", read).all().get();
        }
    }

    @Test
    void evidenceIsPassedOnOnlyWhenItIsStoredAllowedAndUnchanged() throws Exception {
        String id = started();
        byte[] small = "picture".getBytes(StandardCharsets.UTF_8);
        byte[] large = new byte[200_000];
        new java.util.Random(1).nextBytes(large);
        String folder = home + "/" + id + "/" + approved + "/1/";
        STORE.put("/evidence/" + folder + "a.png", small);
        STORE.put("/evidence/" + folder + "b.png", large);
        STORE.put("/evidence/" + folder + "c.png", "altered".getBytes(StandardCharsets.UTF_8));
        test(id, 1, "FAILED", List.of(stored(folder + "a.png", small), stored(folder + "b.png", large), stored(folder + "c.png", small), stored(folder + "gone.png", small),
                Map.of("artifactId", UUID.randomUUID().toString(), "type", "TRACE_ZIP", "state", "DISCARDED", "scanStatus", "SECRET_FOUND", "reasonCode", "SECRET_FOUND")));
        completed(id, "FAILED", 1, null);
        awaitStatus(id, "FAILED");
        String result = run(id).at("/cases/0/resultId");
        var files = lead.get("/api/v1/test-results/" + result).body().at("/attempts/0/artifacts");
        assertThat(files).hasSize(5);
        assertThat(files.toString()).doesNotContain("objectKey").doesNotContain(home.toString());
        var ids = files.valueStream().map(f -> f.get("id").asString()).toList();

        Client viewer = member(home, "VIEWER");
        var picture = viewer.get("/api/v1/artifacts/" + ids.get(0) + "/download");
        assertThat(picture.raw().body()).isEqualTo("picture");
        assertThat(picture.raw().headers().firstValue("Content-Type")).contains("image/png");
        assertThat(picture.raw().headers().firstValue("Content-Security-Policy").orElse("")).contains("sandbox");
        assertThat(picture.raw().headers().firstValue("X-Content-Type-Options")).contains("nosniff");
        assertThat(picture.raw().headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        assertThat(bytes(ids.get(1))).isEqualTo(large);
        assertThat(lead.get("/api/v1/artifacts/" + ids.get(2) + "/download").code()).isEqualTo("ARTIFACT_UNAVAILABLE");
        assertThat(lead.get("/api/v1/artifacts/" + ids.get(3) + "/download").code()).as("removed from the store").isEqualTo("ARTIFACT_REMOVED");
        assertThat(lead.get("/api/v1/artifacts/" + ids.get(3) + "/download").status()).isEqualTo(410);
        assertThat(lead.get("/api/v1/artifacts/" + ids.get(4) + "/download").code()).isEqualTo("ARTIFACT_NOT_STORED");
        assertThat(lead.get("/api/v1/artifacts/" + ids.get(4)).at("/reasonCode")).isEqualTo("SECRET_FOUND");
        Client stranger = member(workspace(), "ADMIN");
        assertThat(stranger.get("/api/v1/artifacts/" + ids.get(0)).status()).isEqualTo(404);
        assertThat(stranger.get("/api/v1/artifacts/" + ids.get(0) + "/download").status()).isEqualTo(404);
        assertThat(STORE_AUTH).allMatch(a -> a.startsWith("AWS4-HMAC-SHA256 Credential=core-key/") && !a.contains("core-secret"));

        String forged = started();
        test(forged, 1, "PASSED", List.of(stored(folder + "a.png", small)));
        Thread.sleep(2000);
        assertThat(run(forged).at("/cases/0/status")).isEqualTo("QUEUED");
    }

    private byte[] bytes(String artifact) throws Exception {
        return HttpClient.newBuilder().cookieHandler(lead.cookies).build().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/artifacts/" + artifact + "/download")).build(),
                HttpResponse.BodyHandlers.ofByteArray()).body();
    }

    @Test
    void openPagesHearAboutEveryChange() throws Exception {
        String id = started();
        var response = HttpClient.newBuilder().cookieHandler(lead.cookies).build().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/test-runs/" + id + "/events"))
                .header("Accept", "text/event-stream").build(), HttpResponse.BodyHandlers.ofInputStream());
        assertThat(response.statusCode()).isEqualTo(200);
        progress(id, "worker-a", "STARTED");
        awaitStatus(id, "RUNNING");
        completed(id, "ERROR", 0, "BROWSER_FAILED");
        List<String> states = new ArrayList<>();
        try (var lines = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            lines.lines().filter(l -> l.startsWith("data:")).forEach(l -> states.add(JSON.readTree(l.substring(5)).get("status").asString()));
        }
        assertThat(states).startsWith("QUEUED").contains("RUNNING").endsWith("ERROR");
    }

    @Test
    void theHistoryCanBeFilteredAndExported() {
        jdbc.update("UPDATE projects SET name = '=HYPERLINK(\"x\")' WHERE id = ?::uuid", project);
        String first = started();
        String second = started();
        lead.post("/api/v1/test-runs/" + first + "/cancel", null);
        var all = lead.get("/api/v1/test-runs");
        assertThat(all.at("/totalItems")).isEqualTo("2");
        assertThat(all.at("/counts/CANCELLED")).isEqualTo("1");
        assertThat(all.at("/items/0/id")).isEqualTo(second);
        String me = all.at("/people/0/id");
        assertThat(lead.get("/api/v1/test-runs?status=CANCELLED&q=run-001&environment=STAGING&projectId=" + project + "&startedBy=" + me).at("/totalItems")).isEqualTo("1");
        assertThat(lead.get("/api/v1/test-runs?status=PASSED").at("/totalItems")).isEqualTo("0");
        assertThat(lead.get("/api/v1/test-runs?startedBy=" + UUID.randomUUID()).at("/totalItems")).isEqualTo("0");
        assertThat(lead.get("/api/v1/test-runs?to=2020-01-01").at("/totalItems")).isEqualTo("0");
        assertThat(lead.get("/api/v1/test-runs?from=2020-01-01").at("/totalItems")).isEqualTo("2");
        assertThat(lead.get("/api/v1/test-runs?from=2026-02-31").hasFieldError("from", "INVALID_VALUE")).isTrue();
        assertThat(lead.get("/api/v1/test-runs?status=DONE&size=101").body().path("fieldErrors")).hasSize(2);
        String csv = lead.get("/api/v1/test-runs/export?status=CANCELLED").raw().body();
        assertThat(csv.lines().toList()).hasSize(2);
        assertThat(csv).contains("SHOP-RUN-001,\"'=HYPERLINK(\"\"x\"\")\",STAGING,1,0,0,0,0,0,1,CANCELLED");
        assertThat(member(workspace(), "ADMIN").get("/api/v1/test-runs/export").raw().body().lines().toList()).hasSize(1);
    }

    @Test
    void aFailedResultIsClassifiedOnceAndStaysAsItIs() {
        String id = started("retryCount", 1);
        assertThat(lead.get("/api/v1/test-results/" + result(id)).body().get("classification").isNull()).isTrue();
        test(id, 1, "FAILED", List.of());
        test(id, 2, "FAILED", List.of());
        completed(id, "FAILED", 2, null);
        awaitStatus(id, "FAILED");
        String result = result(id);
        var before = awaitClassification(result, "PENDING");
        assertThat(before.body().at("/classification/category").isNull()).isTrue();

        assertThat(questions(result)).hasSize(1);
        var question = questions(result).getFirst();
        assertThat(contracts.violations("events/" + Topics.FAILURE_CLASSIFICATION_REQUESTED, question.toString())).isEmpty();
        assertThat(question.get("idempotencyKey").asString()).isEqualTo(result + ":2");
        assertThat(question.get("workspaceId").asString()).isEqualTo(home.toString());
        assertThat(question.at("/payload/runId").asString()).isEqualTo(id);
        assertThat(question.at("/payload/attempt").asInt()).isEqualTo(2);
        assertThat(question.at("/payload/failure/errorMessageRedacted").asString()).isEqualTo("Try 2 found nothing");
        assertThat(question.at("/payload/failure/httpStatusCounts/2xx").asInt()).isEqualTo(4);
        assertThat(question.at("/payload/history")).hasSize(1);
        assertThat(question.toString()).doesNotContain("RG_QA", "signature", "http://");

        send(home, UUID.randomUUID(), answer(result, "NETWORK_FAILURE", 0.9));
        var good = answer(result, "APPLICATION_BUG", 0.71234);
        good.put("attempt", 2);
        send(workspace(), UUID.randomUUID(), good);
        send(home, UUID.randomUUID(), answer(UUID.randomUUID().toString(), "NETWORK_FAILURE", 0.9));
        send(home, UUID.randomUUID(), good);
        var done = awaitClassification(result, "COMPLETED");
        assertThat(done.at("/classification/category")).isEqualTo("APPLICATION_BUG");
        assertThat(done.at("/classification/score")).isEqualTo("0.71234");
        assertThat(done.at("/classification/modelVersion")).isEqualTo("test-model-1");
        assertThat(done.at("/classification/flakiness/flaky")).isEqualTo("true");
        assertThat(done.at("/classification/flakiness/passes")).isEqualTo("2");
        var other = answer(result, "UNKNOWN", 0.2);
        other.put("attempt", 2);
        send(home, UUID.randomUUID(), other);
        await().pollDelay(Duration.ofSeconds(2)).until(() -> true);
        assertThat(lead.get("/api/v1/test-results/" + result).body()).isEqualTo(done.body());
        assertThatThrownBy(() -> jdbc.update("UPDATE failure_classifications SET category = 'UNKNOWN' WHERE test_run_case_id = ?::uuid", result)).hasMessageContaining("permanent");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM failure_classifications WHERE test_run_case_id = ?::uuid", result)).hasMessageContaining("permanent");
        for (String part : List.of("/result", "/run", "/attempts")) {
            assertThat(done.body().at(part)).isEqualTo(before.body().at(part));
        }
        assertThat(lead.post("/api/v1/test-results/" + result + "/classification", null).code()).isEqualTo("INVALID_TRANSITION");
        assertThat(member(workspace(), "ADMIN").post("/api/v1/test-results/" + result + "/classification", null).status()).isEqualTo(404);
        Client viewer = member(home, "VIEWER");
        assertThat(viewer.get("/api/v1/test-results/" + result).at("/classification/category")).isEqualTo("APPLICATION_BUG");
        assertThat(viewer.post("/api/v1/test-results/" + result + "/classification", null).status()).isEqualTo(403);
    }

    @Test
    void onlyComparableRunsAreInTheHistory() {
        List<String> runs = new ArrayList<>();
        runs.add(failed("FAILED", "2.0.0+none"));
        runs.add(failed("FAILED", null));
        runs.add(failed("ERROR", "1.0.0+none"));
        for (int i = 0; i < 12; i++) {
            runs.add(i % 3 == 0 ? failed("TIMED_OUT", "1.0.0+none") : failed(i % 3 == 1 ? "PASSED" : "FAILED", "1.0.0+none"));
        }
        lead.post("/api/v1/test-runs/" + started() + "/cancel", null);
        String waited = started();
        String last = failed("FAILED", "1.0.0+none");
        var history = questions(result(last)).getFirst().at("/payload/history");
        assertThat(history).hasSize(10);
        assertThat(history.valueStream().map(h -> h.get("outcome").asString()).toList())
                .containsExactly("FAILED", "FAILED", "PASSED", "TIMED_OUT", "FAILED", "PASSED", "TIMED_OUT", "FAILED", "PASSED", "TIMED_OUT");
        assertThat(history).allMatch(h -> h.get("buildLabel").asString().equals("build-1") && h.get("environmentVersion").asInt() == 1);
        test(waited, 1, "TIMED_OUT", List.of());
        completed(waited, "FAILED", 1, null);
        awaitStatus(waited, "FAILED");
        assertThat(questions(result(waited)).getFirst().at("/payload/history").valueStream().limit(2).map(h -> h.get("outcome").asString()).toList()).containsExactly("TIMED_OUT", "FAILED");

        assertThat(questions(result(runs.get(1))).getFirst().at("/payload/history")).isEmpty();
        assertThat(questions(result(runs.get(2))).getFirst().at("/payload/history")).isEmpty();
        assertThat(questions(result(runs.get(4)))).isEmpty();

        var e = lead.get("/api/v1/environments/" + env);
        assertThat(lead.patch("/api/v1/environments/" + env, Map.of("allowedRoutePrefixes", List.of("/login"), "version", e.body().at("/version").asLong())).status()).isEqualTo(200);
        jdbc.update("UPDATE worker_tasks SET environment_version = 2 WHERE environment_id = ?::uuid", env);
        String changed = failed("FAILED", "1.0.0+none");
        awaitStatus(changed, "FAILED");
        assertThat(questions(result(changed)).getFirst().at("/payload/history")).hasSize(1);
    }

    @Test
    void withoutAnAnswerAPersonCanAskAgainAndALateAnswerStillCounts() {
        String id = failed("FAILED", "1.0.0+none");
        awaitStatus(id, "FAILED");
        String result = result(id);
        awaitClassification(result, "PENDING");
        lead.key = UUID.randomUUID().toString();
        assertThat(lead.post("/api/v1/test-results/" + result + "/classification", null).code()).isEqualTo("INVALID_TRANSITION");
        String overdue = "UPDATE failure_classifications SET requested_at = now() - interval '11 minutes' WHERE test_run_case_id = ?::uuid";
        jdbc.update(overdue, result);
        awaitClassification(result, "FAILED");
        assertThat(run(id).at("/cases/0/status")).isEqualTo("FAILED");
        var again = lead.post("/api/v1/test-results/" + result + "/classification", null);
        assertThat(again.status()).as(again.body().toString()).isEqualTo(202);
        assertThat(again.at("/status")).isEqualTo("PENDING");
        assertThat(questions(result)).hasSize(2);
        assertThat(questions(result).get(1).at("/payload")).isEqualTo(questions(result).get(0).at("/payload"));
        assertThat(lead.get("/api/v1/audit-events?entityId=" + id).body().toString()).contains("CLASSIFICATION_REQUESTED");
        jdbc.update(overdue, result);
        awaitClassification(result, "FAILED");
        send(home, UUID.randomUUID(), answer(result, "UNKNOWN", 0.31));
        assertThat(awaitClassification(result, "COMPLETED").at("/classification/category")).isEqualTo("UNKNOWN");
    }

    @Test
    void aResultWithoutARecordedFailureIsNotAskedAbout() {
        String lost = started();
        progress(lost, "worker-a", "STARTED");
        progress(lost, "worker-a", "STEP_COMPLETED", "testCaseVersionId", approved, "attempt", 1, "step", step(1, "PASSED"));
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(run(lost).at("/cases/0/status")).isEqualTo("RUNNING"));
        lead.key = UUID.randomUUID().toString();
        assertThat(lead.post("/api/v1/test-results/" + result(lost) + "/classification", null).code()).isEqualTo("INVALID_TRANSITION");
        jdbc.update("UPDATE test_runs SET lease_expires_at = now() - interval '1 second' WHERE id = ?::uuid", lost);
        awaitStatus(lost, "ERROR");
        assertThat(run(lost).at("/cases/0/status")).isEqualTo("ERROR");
        assertThat(questions(result(lost))).isEmpty();
        assertThat(lead.post("/api/v1/test-results/" + result(lost) + "/classification", null).code()).isEqualTo("NOTHING_TO_CLASSIFY");
    }

    @Test
    void anAnswerAgainstTheRulesGoesToTheDlq() {
        String id = failed("FAILED", "1.0.0+none");
        awaitStatus(id, "FAILED");
        String result = result(id);
        var flaky = answer(result, "FLAKY_TEST", 1);
        flaky.put("classificationSource", "RULE_BASED");
        var certain = answer(result, "NETWORK_FAILURE", 1.2);
        try (var reader = new org.apache.kafka.clients.consumer.KafkaConsumer<String, String>(Map.of("bootstrap.servers", KAFKA.getBootstrapServers(), "group.id", "dlq-" + UUID.randomUUID(),
                "auto.offset.reset", "earliest", "key.deserializer", org.apache.kafka.common.serialization.StringDeserializer.class,
                "value.deserializer", org.apache.kafka.common.serialization.StringDeserializer.class))) {
            reader.subscribe(List.of(Topics.dlqFor(Topics.FAILURE_CLASSIFICATION_COMPLETED)));
            send(home, UUID.randomUUID(), flaky);
            send(home, UUID.randomUUID(), certain);
            List<String> dead = new ArrayList<>();
            await().atMost(Duration.ofSeconds(30)).until(() -> {
                reader.poll(Duration.ofMillis(300)).forEach(r -> {
                    if (result.equals(r.key())) {
                        dead.add(new String(r.headers().lastHeader("rg-error-code").value(), StandardCharsets.UTF_8));
                    }
                });
                return dead.size() >= 4;
            });
            assertThat(dead).hasSize(4).containsOnly("CONTRACT_VIOLATION");
        }
        assertThat(lead.get("/api/v1/test-results/" + result).at("/classification/status")).isEqualTo("PENDING");
    }
}
