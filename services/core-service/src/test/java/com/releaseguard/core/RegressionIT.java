package com.releaseguard.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.releaseguard.core.Client.Reply;
import com.releaseguard.core.messaging.Topics;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

class RegressionIT extends RunSetup {

    private static final String WHY = "Checked by hand on the test server.";

    private Reply approve(Object... changes) {
        var made = create(changes);
        assertThat(made.status()).as(made.body().toString()).isEqualTo(201);
        return decide(lead, made, "approve");
    }

    private Reply recommended(String query) {
        var reply = lead.get("/api/v1/regression/recommendations?" + query);
        assertThat(reply.status()).as(reply.body().toString()).isEqualTo(200);
        return reply;
    }

    private static List<String> list(Reply reply) {
        return reply.body().path("items").valueStream().map(i -> i.path("displayKey").asString() + " " + i.at("/reasons/0/code").asString() + " " + i.path("suggested").asBoolean()
                + (i.path("blocked").isNull() ? "" : " " + i.at("/blocked/code").asString())).toList();
    }

    private Reply reported() {
        return reported("1.0.0+BUG-04");
    }

    private Reply reported(String build) {
        var made = lead.post("/api/v1/bugs", bug("resultId", result(failed("FAILED", build))));
        assertThat(made.status()).as(made.body().toString()).isEqualTo(201);
        return made;
    }

    private Reply view(Reply bug) {
        return lead.get("/api/v1/bugs/" + bug.at("/summary/id"));
    }

    private Reply move(Reply bug, String status, String note) {
        Map<String, Object> body = new HashMap<>(Map.of("version", view(bug).body().at("/summary/version").asLong(), "status", status));
        body.put("note", note);
        var reply = lead.post("/api/v1/bugs/" + bug.at("/summary/id") + "/transitions", body);
        assertThat(reply.status()).as(reply.body().toString()).isEqualTo(200);
        return reply;
    }

    private Reply resolved(Reply bug) {
        move(bug, "IN_PROGRESS", null);
        return move(bug, "RESOLVED", "Fixed in the session code.");
    }

    private Map<String, Object> suite(String source, String id, Object... versions) {
        return new HashMap<>(Map.of(source, id, "environmentId", env, "testCaseVersionIds", Arrays.asList(versions)));
    }

    private Reply begin(Client person, Map<String, Object> body) {
        person.key = UUID.randomUUID().toString();
        return person.post("/api/v1/regression/runs", body);
    }

    private String check(Reply bug, Object... versions) {
        var reply = begin(lead, suite("bugId", bug.at("/summary/id"), versions));
        assertThat(reply.status()).as(reply.body().toString()).isEqualTo(202);
        return reply.at("/runId");
    }

    private void finish(String run, String build, String... statuses) {
        var cases = run(run).body().path("cases");
        String own = testCaseId;
        for (int i = 0; i < statuses.length; i++) {
            testCaseId = cases.get(i).path("testCaseId").asString();
            test(run, cases.get(i).path("testCaseVersionId").asString(), 1, statuses[i], List.of());
        }
        testCaseId = own;
        completed(run, List.of(statuses).contains("FAILED") ? "FAILED" : "PASSED", statuses.length, null, build);
        await().atMost(Duration.ofSeconds(20)).until(() -> !List.of("QUEUED", "RUNNING").contains(run(run).at("/summary/status")));
    }

    private Reply decided(Client person, Reply bug, String run, String outcome, String note) {
        Map<String, Object> body = new HashMap<>(Map.of("version", view(bug).body().at("/summary/version").asLong(), "runId", run, "outcome", outcome));
        body.put("note", note);
        return person.post("/api/v1/bugs/" + bug.at("/summary/id") + "/fix-verifications", body);
    }

    @Test
    void recommendationsFollowStoredLinksAndSayWhy() {
        var same = approve("title", "Sign in and see the greeting");
        var other = approve("title", "Sign in with a wrong password", "criterionIds", List.of("AC-02"), "expectedAssertions", List.of(step("ASSERT_VISIBLE", "elementRef", "EL-1003", "criterionId", "AC-02")));
        var waiting = create("title", "Sign in on the cart page");
        assertThat(waiting.status()).isEqualTo(201);
        String first = requirement;
        requirement = requirement("Use a coupon", "A coupon lowers the total once.");
        var unrelated = approve("title", "Apply a coupon to the cart");
        requirement = first;
        assertThat(unrelated.status()).isEqualTo(200);
        var bug = reported();

        var found = recommended("bugId=" + bug.at("/summary/id"));
        assertThat(list(found)).containsExactly("SHOP-TC-001 LINKED_TEST true", "SHOP-TC-002 SAME_CRITERION true", "SHOP-TC-004 SAME_CRITERION false NOT_APPROVED", "SHOP-TC-003 SAME_REQUIREMENT false");
        assertThat(found.at("/unrelatedApproved") + found.at("/environment/name") + found.at("/source/displayKey")).isEqualTo("1STAGINGSHOP-BUG-001");
        assertThat(found.at("/items/0/lastResult/status") + found.at("/items/0/lastResult/buildLabel") + found.at("/items/0/stability/failed")).isEqualTo("FAILED1.0.0+BUG-041");
        assertThat(found.at("/items/1/reasons/0/text")).isEqualTo("It checks the same criterion of SHOP-REQ-001: AC-01.");
        assertThat(found.body()).isEqualTo(recommended("bugId=" + bug.at("/summary/id")).body());

        assertThat(list(recommended("testCaseId=" + other.at("/summary/id"))).getFirst()).isEqualTo("SHOP-TC-003 SOURCE_TEST true");
        assertThat(list(recommended("requirementId=" + first))).hasSize(4);
        assertThat(same.status()).isEqualTo(200);

        var now = lead.get("/api/v1/requirements/" + first);
        var edit = lead.patch("/api/v1/requirements/" + first, Map.of("version", now.body().path("version").asLong(), "title", "Sign in", "description", "A registered shopper signs in with email and password.", "priority", "HIGH",
                "acceptanceCriteria", List.of(Map.of("key", "AC-01", "description", "Valid details sign the shopper in."), Map.of("key", "AC-02", "description", "Wrong details show a message and keep the email.")), "markReady", true));
        assertThat(edit.status()).as(edit.body().toString()).isEqualTo(200);
        var changed = recommended("requirementId=" + first);
        assertThat(list(changed).getFirst()).isEqualTo("SHOP-TC-003 CRITERION_CHANGED true");
        assertThat(changed.at("/items/0/warnings/0/code")).isEqualTo("OLDER_REVISION");
    }

    @Test
    void theEnvironmentAndTheSourceAreChecked() {
        for (String wrong : List.of("", "bugId=" + UUID.randomUUID() + "&testCaseId=" + testCaseId)) {
            assertThat(lead.get("/api/v1/regression/recommendations?" + wrong).body().at("/fieldErrors/0/field").asString()).isEqualTo("source");
        }
        assertThat(lead.get("/api/v1/regression/recommendations?testCaseId=" + testCaseId + "&environmentId=" + UUID.randomUUID()).status()).isEqualTo(404);
        var second = lead.post("/api/v1/projects/" + project + "/environments", Map.of("name", "QA", "baseUrl", "http://buggyshop:3001", "allowedRoutePrefixes", List.of("/login"), "healthCheckPath", "/health",
                "browser", "CHROMIUM", "credentialRefs", Map.of()));
        assertThat(second.status()).as(second.body().toString()).isEqualTo(201);
        assertThat(list(recommended("testCaseId=" + testCaseId + "&environmentId=" + second.at("/id")))).containsExactly("SHOP-TC-001 SOURCE_TEST false WRONG_ENVIRONMENT");
        var body = suite("testCaseId", testCaseId, approved);
        body.put("environmentId", second.at("/id"));
        assertThat(begin(lead, body).hasFieldError("testCaseVersionIds[0]", "WRONG_ENVIRONMENT")).isTrue();

        requirement = requirement("Use a coupon", "A coupon lowers the total once.");
        var unrelated = approve("title", "Apply a coupon to the cart");
        assertThat(begin(lead, suite("testCaseId", testCaseId, approved, unrelated.at("/summary/versionId"))).hasFieldError("testCaseVersionIds[1]", "NOT_RECOMMENDED")).isTrue();
        assertThat(begin(lead, suite("testCaseId", testCaseId)).hasFieldError("testCaseVersionIds", "INVALID_VALUE")).isTrue();
        assertThat(begin(lead, suite("testCaseId", testCaseId, approved, approved)).hasFieldError("testCaseVersionIds", "INVALID_VALUE")).isTrue();
        assertThat(begin(lead, suite("testCaseId", testCaseId, (Object) null)).hasFieldError("testCaseVersionIds", "INVALID_VALUE")).isTrue();
        var retries = suite("testCaseId", testCaseId, approved);
        retries.put("retryCount", 3);
        assertThat(begin(lead, retries).hasFieldError("retryCount", "OUT_OF_RANGE")).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM test_runs WHERE workspace_id = ?", Integer.class, home)).isZero();

        jdbc.update("UPDATE environments SET status = 'CONNECTION_ERROR' WHERE id = ?::uuid", env);
        assertThat(begin(lead, suite("testCaseId", testCaseId, approved)).code()).isEqualTo("ENVIRONMENT_NOT_CONNECTED");
    }

    @Test
    void aRegressionRunIsAnOrdinaryRunThatKnowsItsReasons() {
        String run = begin(lead, suite("testCaseId", testCaseId, approved)).at("/runId");
        var view = run(run);
        assertThat(view.at("/summary/trigger") + view.at("/summary/regressionFor/type") + view.at("/summary/regressionFor/displayKey")).isEqualTo("REGRESSIONTEST_CASESHOP-TC-001");
        assertThat(view.body().path("reasons").path(approved).get(0).path("code").asString()).isEqualTo("SOURCE_TEST");
        assertThat(view.body().at("/settings/retryCount").asInt()).isZero();
        assertThat(sent(Topics.EXECUTION_RUN_REQUESTED, run).at("/payload/signature/value").asString()).isNotBlank();
        String plain = started();
        assertThat(run(plain).body().at("/summary/regressionFor").isNull() && run(plain).body().path("reasons").isEmpty()).isTrue();
        var listed = lead.get("/api/v1/test-runs?trigger=REGRESSION");
        assertThat(listed.at("/totalItems") + listed.at("/items/0/id")).isEqualTo("1" + run);
        assertThat(lead.get("/api/v1/test-runs?trigger=ROBOT").hasFieldError("trigger", "INVALID_VALUE")).isTrue();
        assertThat(lead.get("/api/v1/audit-events?entityId=" + run).body().toString()).contains("REGRESSION_RUN_REQUESTED", "SHOP-TC-001");
        for (String change : List.of("UPDATE regression_runs SET reasons = '{}' WHERE test_run_id = ?::uuid", "DELETE FROM regression_runs WHERE test_run_id = ?::uuid")) {
            assertThatThrownBy(() -> jdbc.update(change, run)).hasMessageContaining("permanent");
        }
        assertThatThrownBy(() -> jdbc.update("INSERT INTO regression_runs (test_run_id, workspace_id, project_id, source_type, test_case_id, reasons) SELECT ?::uuid, ?, ?::uuid, 'TEST_CASE', ?::uuid, '{}'",
                plain, home, project, testCaseId)).hasMessageContaining("fit its source");
    }

    @Test
    void aFixIsVerifiedOnlyByAPersonAfterACleanPass() {
        var bug = reported();
        String id = bug.at("/summary/id");
        assertThat(view(bug).at("/fix/state") + view(bug).at("/requirement/displayKey")).isEqualTo("NOT_RESOLVEDSHOP-REQ-001");
        assertThat(begin(lead, suite("bugId", id, approved)).code()).isEqualTo("BUG_NOT_RESOLVED");
        assertThat(resolved(bug).at("/fix/state")).isEqualTo("NOT_CHECKED");

        String run = check(bug, approved);
        assertThat(view(bug).at("/fix/state")).isEqualTo("CHECKING");
        assertThat(decided(lead, bug, run, "VERIFIED", null).code()).isEqualTo("INVALID_TRANSITION");
        assertThat(begin(lead, suite("bugId", id, approved)).code()).isEqualTo("CHECK_RUNNING");
        finish(run, "1.0.0+none", "PASSED");
        var waiting = view(bug);
        assertThat(waiting.at("/fix/state") + waiting.at("/fix/checks/0/evidence") + waiting.at("/summary/status")).isEqualTo("DECISION_NEEDEDPASSEDRESOLVED");
        assertThat(waiting.body().at("/summary/fixDecision").isNull()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM fix_verifications WHERE bug_id = ?::uuid", Integer.class, id)).isZero();

        Client developer = member(home, "DEVELOPER");
        var verified = decided(developer, bug, run, "VERIFIED", null);
        assertThat(verified.status()).as(verified.body().toString()).isEqualTo(201);
        assertThat(verified.at("/fix/state") + verified.at("/summary/status") + verified.at("/summary/fixDecision") + verified.at("/fix/checks/0/decision/by")).isEqualTo("VERIFIEDRESOLVEDVERIFIEDDEVELOPER");
        assertThat(decided(lead, bug, run, "FAILED", WHY).code()).isEqualTo("ALREADY_DECIDED");
        var closed = move(bug, "CLOSED", null);
        assertThat(closed.at("/fix/state")).isEqualTo("VERIFIED");
        assertThat(begin(lead, suite("bugId", id, approved)).code()).isEqualTo("BUG_NOT_RESOLVED");
        assertThat(lead.get("/api/v1/audit-events?size=50&entityId=" + id).body().toString()).contains("BUG_FIX_DECIDED", "\"fixVerified\":true");
        for (String change : List.of("UPDATE fix_verifications SET outcome = 'FAILED' WHERE bug_id = ?::uuid", "DELETE FROM fix_verifications WHERE bug_id = ?::uuid",
                "UPDATE bug_reports SET requirement_id = NULL WHERE id = ?::uuid")) {
            assertThatThrownBy(() -> jdbc.update(change, id)).as(change).hasMessageContaining("permanent");
        }
    }

    @Test
    void aFailedFixReopensTheBugAndOldRunsNoLongerCount() {
        var bug = reported();
        resolved(bug);
        String run = check(bug, approved);
        finish(run, "1.0.0+BUG-04", "FAILED");
        var after = view(bug);
        assertThat(after.at("/fix/checks/0/evidence")).isEqualTo("FAILED");
        assertThat(after.body().at("/fix/checks/0/findings").valueStream().map(f -> f.asString())).containsExactly("TESTS_FAILED", "SAME_BUILD");
        assertThat(decided(lead, bug, run, "VERIFIED", WHY).code()).isEqualTo("FIX_NOT_PROVEN");
        assertThat(decided(lead, bug, run, "FAILED", "No").hasFieldError("note", "TOO_SHORT")).isTrue();
        var stale = lead.post("/api/v1/bugs/" + bug.at("/summary/id") + "/fix-verifications", Map.of("version", 0, "runId", run, "outcome", "FAILED", "note", WHY));
        assertThat(stale.code()).isEqualTo("STALE_UPDATE");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO fix_verifications (id, bug_id, test_run_id, bug_resolved_at, evidence, outcome, decided_by) SELECT gen_random_uuid(), b.id, ?::uuid, b.resolved_at, 'PASSED', 'VERIFIED', "
                + "b.created_by FROM bug_reports b WHERE b.id = ?::uuid", run, bug.at("/summary/id"))).hasMessageContaining("do not allow");

        var reopened = decided(lead, bug, run, "FAILED", WHY);
        assertThat(reopened.at("/summary/status") + reopened.at("/fix/state")).as(reopened.body().toString()).isEqualTo("OPENFAILED");
        assertThat(reopened.body().path("history").valueStream().map(h -> h.path("note").asString("")).toList().getLast()).isEqualTo("The fix failed in " + run(run).at("/summary/displayKey") + ": " + WHY);

        assertThat(resolved(bug).at("/fix/state")).isEqualTo("NOT_CHECKED");
        assertThat(view(bug).body().at("/fix/checks/0/current").asBoolean()).isFalse();
        assertThat(recommended("bugId=" + bug.at("/summary/id")).body().at("/items/0/reasons").valueStream().map(r -> r.path("code").asString())).containsExactly("LINKED_TEST", "FAILED_FIX_CHECK");
        String second = check(bug, approved);
        finish(second, "1.0.1+none", "PASSED");
        assertThat(decided(lead, bug, second, "VERIFIED", null).at("/fix/state")).isEqualTo("VERIFIED");
    }

    @Test
    void anUnclearResultLeavesTheBugUnresolvedByTheCheck() {
        var same = approve("title", "Sign in and see the greeting");
        var bug = reported();
        resolved(bug);
        String without = check(bug, same.at("/summary/versionId"));
        finish(without, "1.0.0+none", "PASSED");
        assertThat(view(bug).at("/fix/checks/0/evidence") + view(bug).at("/fix/checks/0/findings/0")).isEqualTo("INCONCLUSIVELINKED_TEST_MISSING");
        assertThat(decided(lead, bug, without, "VERIFIED", WHY).code()).isEqualTo("FIX_NOT_PROVEN");
        var open = decided(lead, bug, without, "UNRESOLVED", WHY);
        assertThat(open.at("/fix/state") + open.at("/summary/status") + open.at("/summary/fixDecision")).isEqualTo("UNRESOLVEDRESOLVEDUNRESOLVED");

        String lost = check(bug, approved, same.at("/summary/versionId"));
        progress(lost, "worker-1", "STARTED");
        await().atMost(Duration.ofSeconds(20)).until(() -> run(lost).at("/summary/status").equals("RUNNING"));
        jdbc.update("UPDATE test_runs SET lease_expires_at = now() - interval '1 second' WHERE id = ?::uuid", lost);
        awaitStatus(lost, "ERROR");
        assertThat(view(bug).at("/fix/checks/0/evidence") + view(bug).at("/fix/state")).isEqualTo("INCONCLUSIVEDECISION_NEEDED");

        String mixed = check(bug, approved, same.at("/summary/versionId"));
        finish(mixed, "1.0.0+none", "PASSED", "FAILED");
        assertThat(view(bug).at("/fix/checks/0/evidence") + view(bug).at("/fix/checks/0/passed")).isEqualTo("FAILED1");
        String cancelled = check(bug, approved);
        assertThat(lead.post("/api/v1/test-runs/" + cancelled + "/cancel", null).status()).isEqualTo(202);
        assertThat(view(bug).at("/fix/checks/0/evidence")).isEqualTo("INCONCLUSIVE");
        assertThat(check(bug, approved)).isNotBlank();
    }

    @Test
    void theSameRequestStartsOneRun() throws Exception {
        var bug = reported();
        resolved(bug);
        var body = suite("bugId", bug.at("/summary/id"), approved);
        lead.key = "same-key-" + UUID.randomUUID();
        try (var two = Executors.newFixedThreadPool(4)) {
            var replies = new ArrayList<String>();
            Callable<Reply> request = () -> lead.post("/api/v1/regression/runs", body);
            for (var reply : two.invokeAll(List.of(request, request, request, request))) {
                assertThat(reply.get().status()).as(reply.get().body().toString()).isEqualTo(202);
                replies.add(reply.get().at("/runId"));
            }
            assertThat(replies).containsOnly(replies.getFirst());
            move(bug, "OPEN", "It happened again today.");
            assertThat(lead.post("/api/v1/regression/runs", body).at("/runId")).isEqualTo(replies.getFirst());
        }
        body.put("runNote", "Another request");
        assertThat(lead.post("/api/v1/regression/runs", body).code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        lead.key = null;
        assertThat(lead.post("/api/v1/regression/runs", body).code()).isEqualTo("IDEMPOTENCY_KEY_REQUIRED");

        resolved(bug);
        Client other = member(home, "QA_ENGINEER");
        try (var two = Executors.newFixedThreadPool(2)) {
            var replies = two.invokeAll(List.of(() -> begin(lead, suite("bugId", bug.at("/summary/id"), approved)).status(), () -> begin(other, suite("bugId", bug.at("/summary/id"), approved)).status()));
            assertThat(List.of(replies.get(0).get(), replies.get(1).get())).containsExactlyInAnyOrder(202, 409);
        }
    }

    @Test
    void viewersOnlyReadAndOtherWorkspacesSeeNothing() {
        var bug = reported();
        resolved(bug);
        String id = bug.at("/summary/id");
        String run = check(bug, approved);
        finish(run, "1.0.0+none", "PASSED");
        Client viewer = member(home, "VIEWER");
        Client stranger = member(workspace(), "ADMIN");
        for (String query : List.of("bugId=" + id, "testCaseId=" + testCaseId, "requirementId=" + requirement)) {
            assertThat(viewer.get("/api/v1/regression/recommendations?" + query).status()).isEqualTo(200);
            assertThat(stranger.get("/api/v1/regression/recommendations?" + query).status()).isEqualTo(404);
        }
        var body = suite("bugId", id, approved);
        assertThat(begin(viewer, body).status()).isEqualTo(403);
        assertThat(begin(stranger, body).status()).isEqualTo(404);
        assertThat(decided(viewer, bug, run, "VERIFIED", null).status()).isEqualTo(403);
        assertThat(decided(stranger, bug, run, "VERIFIED", null).status()).isEqualTo(404);
        assertThat(stranger.get("/api/v1/test-runs?trigger=REGRESSION").at("/totalItems")).isEqualTo("0");
        var other = reported();
        resolved(other);
        assertThat(decided(lead, other, run, "VERIFIED", null).status()).isEqualTo(404);

        assertThat(lead.post("/api/v1/projects/" + project + "/archive", Map.of("version", lead.get("/api/v1/projects/" + project).body().path("version").asLong())).status()).isEqualTo(200);
        assertThat(recommended("bugId=" + id).status()).isEqualTo(200);
        assertThat(begin(lead, body).code()).isEqualTo("PROJECT_ARCHIVED");
        assertThat(decided(lead, bug, run, "VERIFIED", null).code()).isEqualTo("PROJECT_ARCHIVED");
    }

    @Test
    void aBugWithoutATestCanNameItsRequirement() {
        var made = lead.post("/api/v1/bugs", bug("projectId", project, "requirementId", requirement));
        assertThat(made.status()).as(made.body().toString()).isEqualTo(201);
        assertThat(made.at("/requirement/displayKey")).isEqualTo("SHOP-REQ-001");
        assertThat(list(recommended("bugId=" + made.at("/summary/id")))).containsExactly("SHOP-TC-001 SAME_REQUIREMENT false");
        resolved(made);
        String run = check(made, approved);
        finish(run, "1.0.0+none", "PASSED");
        assertThat(decided(lead, made, run, "VERIFIED", null).at("/fix/state")).isEqualTo("VERIFIED");

        assertThat(lead.post("/api/v1/bugs", bug("projectId", project, "requirementId", UUID.randomUUID())).hasFieldError("requirementId", "INVALID_VALUE")).isTrue();
        assertThat(lead.post("/api/v1/bugs", bug("projectId", project, "requirementId", requirement, "testCaseId", testCaseId)).hasFieldError("requirementId", "INVALID_VALUE")).isTrue();
        var free = lead.post("/api/v1/bugs", bug("projectId", project));
        assertThat(list(recommended("bugId=" + free.at("/summary/id")))).isEmpty();
    }
}
