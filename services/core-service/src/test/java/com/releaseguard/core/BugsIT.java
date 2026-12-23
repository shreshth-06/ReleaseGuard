package com.releaseguard.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.releaseguard.core.Client.Reply;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class BugsIT extends RunSetup {

    private Seen seen(String category) {
        var seen = new Seen();
        switch (category) {
            case "TEST_SCRIPT_ERROR" -> {
                seen.errorType = "LOCATOR_NOT_FOUND";
                seen.actual = "0 matches";
                seen.matches = 0;
            }
            case "ENVIRONMENT_FAILURE" -> {
                seen.answers = Map.of("2xx", 1, "5xx", 2);
                seen.network = "[{\"method\":\"GET\",\"path\":\"/api/session\",\"type\":\"fetch\",\"status\":503,\"durationMs\":40}]";
            }
            case "NETWORK_FAILURE" -> {
                seen.status = "ERROR";
                seen.errorType = "CONNECTION_FAILED";
                seen.networkFailure = true;
                seen.network = "[{\"method\":\"GET\",\"path\":\"/login\",\"type\":\"document\",\"status\":null,\"durationMs\":40,\"outcome\":\"failed\"}]";
            }
            case "UNKNOWN" -> {
                seen.status = "TIMED_OUT";
                seen.errorType = "ACTION_TIMEOUT";
                seen.timeout = true;
            }
            default -> {
            }
        }
        return seen;
    }

    private Reply ready(String category) throws Exception {
        String result = ended(seen(category));
        suggested(result, category, category.equals("UNKNOWN") ? 0.31 : 0.71);
        var done = investigated(result);
        assertThat(done.at("/summary/status")).as(done.body().toString()).isEqualTo("READY_FOR_REVIEW");
        return done;
    }

    private static Map<String, Object> decision(Reply investigation, Object... values) {
        Map<String, Object> body = new HashMap<>(Map.of("version", investigation.body().at("/summary/version").asLong()));
        for (int i = 0; i < values.length; i += 2) {
            body.put((String) values[i], values[i + 1]);
        }
        return body;
    }

    private static String path(Reply investigation, String action) {
        return "/api/v1/investigations/" + investigation.at("/summary/id") + "/" + action;
    }

    private Reply reviewed(Client person, Reply investigation) {
        var reply = person.post(path(investigation, "review"), decision(investigation, "causeConfirmed", false));
        assertThat(reply.status()).as(reply.body().toString()).isEqualTo(200);
        return reply;
    }

    @ParameterizedTest
    @CsvSource({"APPLICATION_BUG, HYPOTHESES", "TEST_SCRIPT_ERROR, HYPOTHESES", "ENVIRONMENT_FAILURE, HYPOTHESES", "NETWORK_FAILURE, HYPOTHESES", "UNKNOWN, INSUFFICIENT_EVIDENCE"})
    void everyKindOfFailureCanBeInvestigated(String category, String outcome) throws Exception {
        var done = ready(category);
        assertThat(done.at("/summary/modelCategory") + " " + done.at("/summary/probableCategory") + " " + done.at("/summary/outcome")).isEqualTo(category + " " + category + " " + outcome);
        assertThat(done.body().at("/summary/simulated").asBoolean()).isTrue();
        assertThat(done.at("/use/provider")).isEqualTo("fake");
        assertThat(done.body().at("/analysis/draftBug").isObject()).isEqualTo(category.equals("APPLICATION_BUG"));
        assertThat(done.at("/analysis/summary")).startsWith("Simulated result");
        var page = lead.get("/api/v1/investigations?category=" + category + "&status=READY_FOR_REVIEW&minScore=0.2&maxScore=0.8&q=shop-inv-001");
        assertThat(page.at("/totalItems") + page.at("/counts/awaitingReview")).isEqualTo("11");
        assertThat(lead.get("/api/v1/investigations?minScore=0.9").at("/totalItems")).isEqualTo("0");
        assertThat(lead.get("/api/v1/investigations?minScore=2&status=OPEN&from=yesterday").body().path("fieldErrors")).hasSize(3);
    }

    @Test
    void onlyAPersonConfirmsACauseAndTheWordsOfTheAiStay() throws Exception {
        var done = ready("APPLICATION_BUG");
        var analysis = done.body().path("analysis");
        for (var wrong : List.of(decision(done), decision(done, "causeConfirmed", true), decision(done, "causeConfirmed", true, "category", "UNKNOWN", "conclusion", "Nobody knows it."),
                decision(done, "causeConfirmed", true, "category", "FLAKY_TEST", "conclusion", "Long enough text."), decision(done, "causeConfirmed", true, "category", "APPLICATION_BUG", "conclusion", "short"),
                decision(done, "causeConfirmed", false, "category", "APPLICATION_BUG"))) {
            assertThat(lead.post(path(done, "review"), wrong).status()).as(wrong.toString()).isEqualTo(400);
        }
        var stale = decision(done, "causeConfirmed", false);
        stale.put("version", 0);
        assertThat(lead.post(path(done, "review"), stale).code()).isEqualTo("STALE_UPDATE");

        Client developer = member(home, "DEVELOPER");
        var after = developer.post(path(done, "review"), decision(done, "causeConfirmed", true, "category", "ENVIRONMENT_FAILURE", "conclusion", "The test server had no database."));
        assertThat(after.at("/summary/status")).as(after.body().toString()).isEqualTo("REVIEWED");
        assertThat(after.at("/summary/decision/by") + after.at("/summary/decision/category") + after.at("/summary/decision/conclusion")).isEqualTo("DEVELOPERENVIRONMENT_FAILUREThe test server had no database.");
        assertThat(after.at("/summary/probableCategory")).isEqualTo("APPLICATION_BUG");
        assertThat(after.body().path("analysis")).isEqualTo(analysis);
        assertThat(lead.post(path(after, "review"), decision(after, "causeConfirmed", false)).code()).isEqualTo("INVALID_TRANSITION");
        assertThat(lead.post(path(after, "dismiss"), decision(after, "reason", "Changed my mind.")).code()).isEqualTo("INVALID_TRANSITION");
        assertThat(lead.get("/api/v1/audit-events?entityId=" + done.at("/summary/id")).body().toString()).contains("INVESTIGATION_REVIEWED", "ENVIRONMENT_FAILURE");

        String id = done.at("/summary/id");
        for (String change : List.of("UPDATE investigations SET conclusion = 'x' WHERE id = ?::uuid", "UPDATE investigations SET status = 'READY_FOR_REVIEW' WHERE id = ?::uuid",
                "DELETE FROM investigations WHERE id = ?::uuid", "UPDATE investigation_requests SET created_at = now() WHERE investigation_id = ?::uuid")) {
            assertThatThrownBy(() -> jdbc.update(change, id)).as(change).hasMessageContaining("permanent");
        }
        var second = investigated(done.at("/summary/resultId"));
        assertThatThrownBy(() -> jdbc.update("UPDATE investigations SET analysis_json = '{}' WHERE id = ?::uuid", second.at("/summary/id"))).hasMessageContaining("permanent");
        assertThatThrownBy(() -> jdbc.update("UPDATE investigations SET cause_confirmed = true, confirmed_category = 'APPLICATION_BUG', conclusion = 'x' WHERE id = ?::uuid", second.at("/summary/id")))
                .hasMessageContaining("only_a_review_confirms");
        assertThat(lead.get("/api/v1/investigations?resultId=" + done.at("/summary/resultId")).at("/totalItems")).isEqualTo("2");
    }

    @Test
    void aDismissalNeedsAReason() throws Exception {
        var done = ready("UNKNOWN");
        assertThat(lead.post(path(done, "dismiss"), decision(done, "reason", "No")).hasFieldError("reason", "TOO_SHORT")).isTrue();
        var gone = lead.post(path(done, "dismiss"), decision(done, "reason", "The run was started by mistake."));
        assertThat(gone.at("/summary/status") + gone.at("/summary/decision/dismissReason")).isEqualTo("DISMISSEDThe run was started by mistake.");
        assertThat(lead.post(path(done, "create-bug"), bug()).code()).isEqualTo("REVIEW_REQUIRED");
    }

    @Test
    void oneOpenInvestigationPerResultAndOnlyForFailures() throws Exception {
        assertThat(asked(lead, result(failed("PASSED", "1.0.0+none"))).code()).isEqualTo("NOTHING_TO_INVESTIGATE");
        assertThat(asked(lead, UUID.randomUUID().toString()).status()).isEqualTo(404);
        String result = ended(new Seen());
        Client other = member(home, "QA_ENGINEER");
        try (var two = Executors.newFixedThreadPool(2)) {
            var replies = two.invokeAll(List.of(() -> asked(lead, result).status(), () -> asked(other, result).status()));
            assertThat(List.of(replies.get(0).get(), replies.get(1).get())).containsExactlyInAnyOrder(202, 409);
        }
    }

    @Test
    void viewersOnlyReadAndOtherWorkspacesSeeNothing() throws Exception {
        var done = ready("APPLICATION_BUG");
        String result = done.at("/summary/resultId");
        reviewed(lead, done);
        var made = lead.post(path(done, "create-bug"), bug());
        String id = made.at("/summary/id");
        Client viewer = member(home, "VIEWER");
        for (String read : List.of("investigations", "investigations/" + done.at("/summary/id"), "bugs", "bugs/" + id)) {
            assertThat(viewer.get("/api/v1/" + read).status()).as(read).isEqualTo(200);
        }
        assertThat(viewer.get("/api/v1/bugs").body().toString()).doesNotContain("@");
        Client stranger = member(workspace(), "ADMIN");
        assertThat(stranger.get("/api/v1/investigations").at("/totalItems") + stranger.get("/api/v1/bugs").at("/totalItems")).isEqualTo("00");
        assertThat(stranger.get("/api/v1/bugs").body().path("people")).hasSize(1);
        assertThat(stranger.get("/api/v1/investigations/" + done.at("/summary/id")).status() + stranger.get("/api/v1/bugs/" + id).status()).isEqualTo(808);
        Map<String, Object> writes = Map.of("test-results/" + result + "/investigation", Map.of(), "investigations/" + done.at("/summary/id") + "/review", decision(done, "causeConfirmed", false),
                "investigations/" + done.at("/summary/id") + "/dismiss", decision(done, "reason", "A reason that is long enough."), "investigations/" + done.at("/summary/id") + "/retry", Map.of(),
                "investigations/" + done.at("/summary/id") + "/create-bug", bug(), "bugs", bug("resultId", result), "bugs/" + id + "/transitions", Map.of("version", 0, "status", "IN_PROGRESS"),
                "bugs/" + id + "/notes", Map.of("text", "Hello"));
        writes.forEach((path, body) -> {
            assertThat(viewer.post("/api/v1/" + path, body).status()).as(path).isEqualTo(403);
            assertThat(stranger.post("/api/v1/" + path, body).status()).as(path).isEqualTo(404);
        });
        var edit = bug("version", 0);
        assertThat(viewer.patch("/api/v1/bugs/" + id, edit).status() + stranger.patch("/api/v1/bugs/" + id, edit).status()).isEqualTo(807);
        assertThat(viewer.get("/api/v1/test-results/" + result + "/bug-draft").status() + stranger.get("/api/v1/test-results/" + result + "/bug-draft").status()).isEqualTo(807);
        assertThat(stranger.post("/api/v1/bugs", bug("projectId", project)).status()).isEqualTo(404);
        assertThat(member(home, "DEVELOPER").get("/api/v1/audit-events?size=50").body().toString()).contains("BUG_CREATED", "INVESTIGATION_REVIEWED");
    }

    @Test
    void aDraftBecomesABugOnlyAfterReviewAndThroughAPerson() throws Exception {
        var done = ready("APPLICATION_BUG");
        String result = done.at("/summary/resultId");
        assertThat(lead.post(path(done, "create-bug"), bug()).code()).isEqualTo("REVIEW_REQUIRED");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO bug_reports (id, display_key, workspace_id, project_id, test_case_id, test_case_version_id, test_run_id, test_run_case_id, investigation_id, title, severity, "
                + "priority, observed_behaviour, expected_behaviour, reproduction_steps, created_by) SELECT gen_random_uuid(), 'X', i.workspace_id, i.project_id, c.test_case_id, c.test_case_version_id, c.test_run_id, c.id, "
                + "i.id, 'A title', 'LOW', 'LOW', 'x', 'y', '[\"z\"]', i.requested_by FROM investigations i JOIN test_run_cases c ON c.id = i.test_run_case_id WHERE i.id = ?::uuid", done.at("/summary/id")))
                .hasMessageContaining("reviewed investigation");
        reviewed(lead, done);

        var draft = lead.get("/api/v1/test-results/" + result + "/bug-draft");
        assertThat(draft.status()).as(draft.body().toString()).isEqualTo(200);
        assertThat(draft.body().path("reproductionSteps").valueStream().map(s -> s.asString())).containsExactly("Click the page", "Check heading “Welcome”. Expected: Says “Welcome”");
        assertThat(draft.at("/observedBehaviour")).isEqualTo("Step A1 did not pass. The page shows something else. Observed: Good bye");
        assertThat(draft.body().path("evidence")).hasSize(3);
        assertThat(draft.at("/place/environment") + draft.at("/place/buildLabel")).isEqualTo("STAGING1.0.0+MARKER-LABEL");
        assertThat(lead.get("/api/v1/bugs").at("/totalItems")).isEqualTo("0");

        var files = draft.body().path("evidence").valueStream().map(f -> f.path("id").asString()).toList();
        assertThat(lead.post(path(done, "create-bug"), bug("evidence", List.of(UUID.randomUUID()))).hasFieldError("evidence", "INVALID_VALUE")).isTrue();
        assertThat(lead.post(path(done, "create-bug"), bug("evidence", List.of(files.getFirst(), files.getFirst()))).hasFieldError("evidence", "INVALID_VALUE")).isTrue();
        assertThat(lead.post(path(done, "create-bug"), bug("resultId", result(failed("FAILED", "1.0.0+none")))).hasFieldError("resultId", "INVALID_VALUE")).isTrue();
        var made = lead.post(path(done, "create-bug"), bug("evidence", files));
        assertThat(made.status()).as(made.body().toString()).isEqualTo(201);
        assertThat(made.at("/summary/displayKey") + made.at("/summary/status")).isEqualTo("SHOP-BUG-001OPEN");
        assertThat(made.at("/investigation/displayKey") + made.at("/investigation/causeConfirmed") + made.at("/investigation/simulated")).isEqualTo("SHOP-INV-001falsetrue");
        assertThat(made.at("/requirement/title") + made.at("/summary/test/versionNumber")).isEqualTo("Sign in1");
        assertThat(made.body().path("evidence")).hasSize(3);
        assertThat(made.body().toString()).doesNotContain("buggyshop:3001", "evidence/");
        assertThat(lead.post(path(done, "create-bug"), bug()).code()).isEqualTo("ALREADY_REPORTED");
        assertThat(investigation(done.at("/summary/id")).at("/bug/displayKey")).isEqualTo("SHOP-BUG-001");
        assertThat(lead.get("/api/v1/test-results/" + result).at("/bugs/0/displayKey")).isEqualTo("SHOP-BUG-001");
        for (String change : List.of("UPDATE bug_reports SET investigation_id = NULL WHERE id = ?::uuid", "DELETE FROM bug_reports WHERE id = ?::uuid", "DELETE FROM bug_evidence WHERE bug_id = ?::uuid",
                "UPDATE bug_status_history SET note = 'x' WHERE bug_id = ?::uuid")) {
            assertThatThrownBy(() -> jdbc.update(change, made.at("/summary/id"))).as(change).hasMessageContaining("permanent");
        }
    }

    private Reply move(Client person, Reply bug, String status, String note) {
        Map<String, Object> body = new HashMap<>(Map.of("version", bug.body().at("/summary/version").asLong(), "status", status));
        body.put("note", note);
        return person.post("/api/v1/bugs/" + bug.at("/summary/id") + "/transitions", body);
    }

    @Test
    void aBugFollowsItsStatesAndKeepsItsHistory() {
        var bug = lead.post("/api/v1/bugs", bug("projectId", project, "testCaseId", testCaseId, "expectedBehaviour", null));
        assertThat(bug.status()).as(bug.body().toString()).isEqualTo(201);
        assertThat(bug.body().path("run").isNull() && bug.body().path("place").isNull()).isTrue();
        String id = bug.at("/summary/id");
        for (String wrong : List.of("RESOLVED", "CLOSED", "OPEN")) {
            assertThat(move(lead, bug, wrong, "A reason that is long enough.").code()).as(wrong).isEqualTo("INVALID_TRANSITION");
        }
        Client developer = member(home, "DEVELOPER");
        var working = move(developer, bug, "IN_PROGRESS", null);
        assertThat(working.at("/summary/status")).isEqualTo("IN_PROGRESS");
        assertThat(move(lead, bug, "OPEN", null).code()).isEqualTo("STALE_UPDATE");
        assertThat(move(developer, working, "RESOLVED", null).hasFieldError("note", "REQUIRED")).isTrue();
        var resolved = move(developer, working, "RESOLVED", "Fixed in the session code.");
        var closed = move(lead, resolved, "CLOSED", null);
        assertThat(closed.at("/summary/status")).isEqualTo("CLOSED");
        assertThat(lead.patch("/api/v1/bugs/" + id, bug("version", closed.body().at("/summary/version").asLong())).code()).isEqualTo("INVALID_TRANSITION");
        assertThat(move(lead, closed, "OPEN", "Again").hasFieldError("note", "TOO_SHORT")).isTrue();
        var again = move(lead, closed, "OPEN", "It happened again today.");
        var early = move(member(home, "ADMIN"), again, "CLOSED", "Reported twice, see the other one.");
        assertThat(early.at("/summary/status")).isEqualTo("CLOSED");
        assertThat(early.body().path("history").valueStream().map(h -> h.path("to").asString())).containsExactly("OPEN", "IN_PROGRESS", "RESOLVED", "CLOSED", "OPEN", "CLOSED");

        var noted = lead.post("/api/v1/bugs/" + id + "/notes", Map.of("text", "Seen on <b>two</b> accounts."));
        assertThat(noted.status() + noted.at("/notes/0/text")).isEqualTo("201Seen on <b>two</b> accounts.");
        assertThat(lead.post("/api/v1/bugs/" + id + "/notes", Map.of("text", " ")).status()).isEqualTo(400);
        assertThat(lead.get("/api/v1/audit-events?size=50&entityId=" + id).body().toString()).contains("BUG_CREATED", "BUG_STATUS_CHANGED", "BUG_NOTE_ADDED", "Fixed in the session code.");
    }

    @Test
    void theFormIsCheckedAndChangesAreRecorded() {
        var wrong = lead.post("/api/v1/bugs", new HashMap<>(Map.of("title", "Short", "severity", "URGENT", "observedBehaviour", "Too short", "reproductionSteps", Arrays.asList("ok", " "),
                "assigneeId", UUID.randomUUID(), "evidence", List.of(UUID.randomUUID()))));
        for (String field : List.of("title", "severity", "priority", "observedBehaviour", "reproductionSteps[1]", "assigneeId", "evidence", "projectId")) {
            assertThat(wrong.body().path("fieldErrors").valueStream().map(e -> e.path("field").asString())).contains(field);
        }
        assertThat(lead.post("/api/v1/bugs", bug("projectId", project, "reproductionSteps", Collections.nCopies(31, "x"))).hasFieldError("reproductionSteps", "TOO_MANY")).isTrue();
        assertThat(lead.post("/api/v1/bugs", bug("projectId", project, "testCaseId", UUID.randomUUID())).hasFieldError("testCaseId", "INVALID_VALUE")).isTrue();
        assertThat(lead.post("/api/v1/bugs", bug("projectId", project, "status", "CLOSED")).status()).isEqualTo(400);
        String failed = result(failed("FAILED", "1.0.0+none"));
        assertThat(lead.post("/api/v1/bugs", bug("resultId", failed, "expectedBehaviour", " ")).hasFieldError("expectedBehaviour", "REQUIRED")).isTrue();

        Client developer = member(home, "DEVELOPER");
        var people = lead.get("/api/v1/bugs").body().path("people");
        assertThat(people).hasSize(2);
        String assignee = people.valueStream().filter(p -> p.path("displayName").asString().equals("DEVELOPER")).findFirst().orElseThrow().path("id").asString();
        var made = lead.post("/api/v1/bugs", bug("resultId", failed));
        var changed = developer.patch("/api/v1/bugs/" + made.at("/summary/id"), bug("version", 0, "severity", "CRITICAL", "assigneeId", assignee, "observedBehaviour", "Another long text."));
        assertThat(changed.status()).as(changed.body().toString()).isEqualTo(200);
        assertThat(changed.at("/summary/assignee/displayName") + changed.at("/summary/severity")).isEqualTo("DEVELOPERCRITICAL");
        assertThat(developer.patch("/api/v1/bugs/" + made.at("/summary/id"), bug("version", 0)).code()).isEqualTo("STALE_UPDATE");
        assertThat(lead.get("/api/v1/audit-events?entityId=" + made.at("/summary/id")).body().toString()).contains("BUG_UPDATED", "Nobody", "changedTexts").doesNotContain("Another long text.");

        lead.post("/api/v1/bugs", bug("projectId", project, "title", "Coupon is ignored", "severity", "LOW"));
        var found = lead.get("/api/v1/bugs?severity=CRITICAL&assigneeId=" + assignee + "&projectId=" + project + "&priority=MEDIUM&status=OPEN");
        assertThat(found.at("/totalItems") + found.at("/items/0/displayKey")).isEqualTo("1SHOP-BUG-001");
        assertThat(found.at("/counts/open") + found.at("/counts/highOrCritical")).isEqualTo("11");
        assertThat(lead.get("/api/v1/bugs?q=coupon").at("/totalItems")).isEqualTo("1");
        assertThat(lead.get("/api/v1/bugs?q=100%25").at("/totalItems")).isEqualTo("0");
        assertThat(lead.post("/api/v1/projects/" + project + "/archive", null).status()).isEqualTo(200);
        assertThat(lead.post("/api/v1/bugs", bug("projectId", project)).code()).isEqualTo("PROJECT_ARCHIVED");
        assertThat(lead.get("/api/v1/bugs/" + made.at("/summary/id")).status()).isEqualTo(200);
    }
}
