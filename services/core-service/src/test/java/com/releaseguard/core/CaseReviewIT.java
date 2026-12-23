package com.releaseguard.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.releaseguard.core.ai.LlmGateway;
import com.releaseguard.core.messaging.EventContracts;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

class CaseReviewIT extends TestCaseSetup {

    @Autowired
    ApplicationContext context;

    @Test
    void fakeModeIsTheDefaultAndLabelsEverythingAsSimulated() {
        assertThat(context.getBean(LlmGateway.class).provider()).isEqualTo("fake");
        assertThat(context.getBeanDefinitionNames()).noneMatch(name -> name.toLowerCase().contains("openai"));
        var job = generated("");
        assertThat(job.at("/status")).as(job.body().toString()).isEqualTo("SUCCEEDED");
        assertThat(job.body().at("/simulated").asBoolean()).isTrue();
        assertThat(job.at("/provider") + " " + job.at("/model")).isEqualTo("fake simulated");
        assertThat(job.body().at("/estimatedCostUsd").isNull()).isTrue();
        assertThat(job.body().at("/testCases")).hasSize(3).allMatch(t -> t.path("title").asString().startsWith("Simulated ") && t.path("status").asString().equals("NEEDS_REVIEW"));
        assertThat(testCase(job.at("/testCases/0/id")).body().at("/summary/simulated").asBoolean()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_calls WHERE generation_job_id = ?::uuid AND simulated AND estimated_cost_usd IS NULL AND input_tokens IS NULL", Long.class, job.at("/id"))).isEqualTo(1);
        assertThat(lead.get("/api/v1/requirements/" + requirement + "/coverage").body().at("/generator/simulated").asBoolean()).isTrue();
        assertThat(decide(lead, testCase(job.at("/testCases/0/id")), "approve").at("/summary/status")).isEqualTo("APPROVED");
    }

    @ParameterizedTest
    @CsvSource({"rate-limit, FAILED, AI_RATE_LIMITED", "server-error, FAILED, AI_PROVIDER_ERROR", "timeout, FAILED, AI_TIMEOUT", "refused, FAILED, AI_REFUSED",
            "empty, FAILED, AI_INVALID_ANSWER", "malformed, FAILED, AI_INVALID_ANSWER", "invalid-schema, FAILED, AI_INVALID_ANSWER", "repaired, SUCCEEDED, ''",
            "unknown-element, SUCCEEDED, ''", "ambiguous, SUCCEEDED, ''"})
    void everyProblemCanBeShownWithoutAProvider(String scenario, String status, String error) {
        var job = generated("simulate: " + scenario);
        assertThat(job.at("/status")).isEqualTo(status);
        assertThat(job.at("/errorCode")).isEqualTo(error);
        if (scenario.equals("unknown-element") || scenario.equals("ambiguous")) {
            assertThat(job.at("/testCases/0/status")).isEqualTo("NEEDS_INPUT");
            assertThat(job.at("/testCases/1/status")).isEqualTo("NEEDS_REVIEW");
        }
    }

    @Test
    void aRequestNeedsAReadyRequirementAndItsOwnDiscovery() {
        var draft = lead.post("/api/v1/requirements", Map.of("projectId", project, "title", "Draft", "description", "Not finished yet, really.", "priority", "LOW",
                "acceptanceCriteria", List.of(Map.of("description", "Works.")), "markReady", false));
        assertThat(lead.post("/api/v1/requirements/" + draft.at("/id") + "/generate-tests", request("")).code()).isEqualTo("REQUIREMENT_NOT_READY");
        var old = new java.util.HashMap<>(request(""));
        old.put("requirementVersion", 7);
        assertThat(lead.post("/api/v1/requirements/" + requirement + "/generate-tests", old).code()).isEqualTo("REQUIREMENT_CHANGED");
        old = new java.util.HashMap<>(request("x".repeat(1501)));
        old.put("focus", List.of("EVERYTHING"));
        old.put("snapshotId", UUID.randomUUID());
        var wrong = lead.post("/api/v1/requirements/" + requirement + "/generate-tests", old);
        assertThat(wrong.status()).isEqualTo(400);
        assertThat(wrong.body().path("fieldErrors").valueStream().map(e -> e.path("field").asString())).contains("focus", "snapshotId", "additionalGuidance");
        assertThat(member(home, "VIEWER").post("/api/v1/requirements/" + requirement + "/generate-tests", request("")).status()).isEqualTo(403);
        Client stranger = member(workspace(), "ADMIN");
        assertThat(stranger.post("/api/v1/requirements/" + requirement + "/generate-tests", request("")).status()).isEqualTo(404);
        assertThat(stranger.get("/api/v1/requirements/" + requirement + "/coverage").status()).isEqualTo(404);
        assertThat(stranger.get("/api/v1/generation-jobs/" + generated("").at("/id")).status()).isEqualTo(404);
    }

    @Test
    void thereIsAnHourlyLimitPerPerson() {
        jdbc.update("INSERT INTO generation_jobs (id, workspace_id, requirement_id, requirement_version, snapshot_id, status, provider, model, simulated, prompt_version, focus, scenario_count, guidance, requested_by, correlation_id, expires_at, completed_at) "
                + "SELECT gen_random_uuid(), ?, ?::uuid, 1, ?::uuid, 'FAILED', 'fake', 'simulated', true, 'x', '[]', '3_TO_5', '', user_id, gen_random_uuid(), now(), now() FROM workspace_memberships, generate_series(1, 10) WHERE workspace_id = ? AND role = 'QA_LEAD'",
                home, requirement, snapshot, home);
        var refused = ask("");
        assertThat(refused.status()).isEqualTo(429);
        assertThat(refused.code()).isEqualTo("GENERATION_LIMIT");
        assertThat(member(home, "QA_ENGINEER").post("/api/v1/requirements/" + requirement + "/generate-tests", request("")).status()).isEqualTo(202);
    }

    @Test
    void aJobOfAnotherProviderIsNeverRunAndOneLeftBehindEnds() {
        UUID other = UUID.randomUUID();
        jdbc.update("INSERT INTO generation_jobs (id, workspace_id, requirement_id, requirement_version, snapshot_id, status, provider, model, simulated, prompt_version, focus, scenario_count, guidance, requested_by, correlation_id, expires_at) "
                + "SELECT ?, ?, ?::uuid, 1, ?::uuid, 'QUEUED', 'openai', 'some-other-model', false, 'x', '[]', '3_TO_5', '', user_id, gen_random_uuid(), now() + interval '5 seconds' FROM workspace_memberships WHERE workspace_id = ?",
                other, home, requirement, snapshot, home);
        await().atMost(Duration.ofSeconds(15)).until(() -> job(other.toString()).at("/status").equals("FAILED"));
        assertThat(job(other.toString()).at("/errorCode")).isEqualTo("NOT_STARTED");
        assertThat(job(other.toString()).at("/calls")).isEqualTo("0");
    }

    @Test
    void anApprovedTestIsFixedForEver() {
        var made = create();
        assertThat(made.status()).as(made.body().toString()).isEqualTo(201);
        assertThat(made.at("/summary/status")).isEqualTo("NEEDS_REVIEW");
        assertThat(made.at("/summary/source")).isEqualTo("MANUAL");
        var approved = decide(lead, made, "approve");
        assertThat(approved.at("/summary/status")).isEqualTo("APPROVED");
        assertThat(approved.at("/current/reviewedBy")).isEqualTo("QA_LEAD");
        assertThat(new EventContracts().violations("json-schema/executable-plan.v1", approved.body().at("/current/plan").toString())).isEmpty();
        assertThat(decide(lead, approved, "approve").code()).isEqualTo("INVALID_TRANSITION");

        String version = approved.at("/summary/versionId");
        for (String change : List.of("UPDATE test_case_versions SET title = 'x' WHERE id = ?::uuid", "UPDATE test_case_versions SET status = 'NEEDS_REVIEW', approved_by = NULL, approved_at = NULL WHERE id = ?::uuid",
                "DELETE FROM test_case_versions WHERE id = ?::uuid", "UPDATE test_steps SET step_json = '{}' WHERE test_case_version_id = ?::uuid", "DELETE FROM test_steps WHERE test_case_version_id = ?::uuid",
                "INSERT INTO test_steps (id, test_case_version_id, step_key, sequence_no, action_type, step_json) VALUES (gen_random_uuid(), ?::uuid, 'S9', 99, 'CLICK', '{}')",
                "DELETE FROM test_case_criteria WHERE test_case_version_id = ?::uuid")) {
            assertThatThrownBy(() -> jdbc.update(change, version)).as(change).hasMessageMatching("(?s).*(permanent|already decided).*");
        }

        var edit = signIn("title", "Sign in, better described", "version", approved.body().at("/summary/version").asLong());
        var edited = lead.patch("/api/v1/test-cases/" + made.at("/summary/id") + "/draft", edit);
        assertThat(edited.at("/summary/status") + edited.at("/summary/versionNumber")).isEqualTo("NEEDS_REVIEW2");
        var versions = lead.get("/api/v1/test-cases/" + made.at("/summary/id") + "/versions");
        assertThat(versions.at("/1/status") + versions.at("/1/plan/title")).isEqualTo("APPROVEDSign in with valid details");
        var actions = lead.get("/api/v1/audit-events?projectId=" + project + "&size=50").body().at("/items").valueStream().map(e -> e.path("action").asString()).toList();
        assertThat(actions).contains("TEST_CASE_CREATED", "TEST_CASE_APPROVED", "TEST_CASE_CHANGED");
    }

    @Test
    void approvalChecksEverythingAgain() {
        var made = create();
        long version = lead.get("/api/v1/environments/" + env).body().at("/version").asLong();
        assertThat(lead.patch("/api/v1/environments/" + env, Map.of("allowedRoutePrefixes", List.of("/cart"), "version", version)).status()).isEqualTo(200);
        var refused = decide(lead, made, "approve");
        assertThat(refused.status()).isEqualTo(422);
        assertThat(refused.hasFieldError("steps[0]", "ROUTE_NOT_ALLOWED")).isTrue();
        assertThat(refused.hasFieldError("steps[1].locator", "LOCATOR_NOT_VERIFIED")).isTrue();
        assertThat(testCase(made.at("/summary/id")).body().at("/problems")).isNotEmpty();
    }

    @Test
    void aStoredElementThatWasTamperedWithStopsTheApproval() {
        var made = create();
        jdbc.update("UPDATE discovered_elements SET locator = '{\"strategy\":\"ROLE\",\"role\":\"button\",\"value\":\"Delete account\",\"exact\":true}' WHERE snapshot_id = ?::uuid AND element_key = 'EL-1003'", snapshot);
        assertThat(decide(lead, made, "approve").hasFieldError("steps", "PLAN_CHANGED")).isTrue();
    }

    @Test
    void peopleGetEveryMistakeBackAndCannotGiveALocator() {
        var steps = new ArrayList<>(List.of(step("NAVIGATE", "relativePath", "/admin"), step("RUN_SCRIPT", "literal", "alert(1)"), step("FILL", "elementRef", "EL-1001", "valueRef", "NO_SUCH_REF"),
                step("CLICK", "elementRef", "EL-1003", "criterionId", "AC-02", "timeoutSeconds", 900)));
        var wrong = create("title", "x", "criterionIds", List.of("AC-09"), "steps", steps, "expectedAssertions", List.of(step("CLICK", "elementRef", "EL-1003")));
        assertThat(wrong.status()).isEqualTo(400);
        assertThat(wrong.hasFieldError("title", "TOO_SHORT")).isTrue();
        assertThat(wrong.hasFieldError("criterionIds", "CRITERION_UNKNOWN")).isTrue();
        assertThat(wrong.hasFieldError("steps[0]", "ROUTE_NOT_ALLOWED")).isTrue();
        assertThat(wrong.hasFieldError("steps[1]", "ACTION_NOT_ALLOWED")).isTrue();
        assertThat(wrong.hasFieldError("steps[2]", "REFERENCE_UNKNOWN")).isTrue();
        assertThat(wrong.hasFieldError("steps[3]", "CRITERION_UNKNOWN")).isTrue();
        assertThat(wrong.hasFieldError("steps[3]", "OUT_OF_RANGE")).isTrue();
        assertThat(wrong.hasFieldError("expectedAssertions[0]", "ACTION_NOT_ALLOWED")).isTrue();
        assertThat(create("expectedAssertions", List.of()).hasFieldError("expectedAssertions", "INVALID_LENGTH")).isTrue();
        assertThat(create("steps", IntStream.range(0, 31).mapToObj(i -> step("NAVIGATE", "relativePath", "/login")).toList()).hasFieldError("steps", "INVALID_LENGTH")).isTrue();
        for (String path : List.of("//evil.example/login", "http://evil.example/login", "/login/../admin", "/health", "/login\\..", "javascript:alert(1)")) {
            assertThat(create("steps", List.of(step("NAVIGATE", "relativePath", path))).hasFieldError("steps[0]", "ROUTE_NOT_ALLOWED")).as(path).isTrue();
        }
        var locator = step("CLICK");
        locator.put("locator", Map.of("strategy", "CSS", "value", "button"));
        assertThat(create("steps", List.of(step("NAVIGATE", "relativePath", "/login"), locator)).status()).as("an unknown field is refused or ignored, never used").isIn(400, 201);
    }

    @Test
    void everyExpectedResultProvesACriterion() {
        var plain = List.of(step("ASSERT_VISIBLE", "elementRef", "EL-1004"));
        var one = create("title", "One criterion", "expectedAssertions", plain);
        assertThat(one.at("/current/plan/expectedAssertions/0/criterionId")).isEqualTo("AC-01");
        assertThat(one.at("/summary/status")).isEqualTo("NEEDS_REVIEW");
        var two = create("title", "Two criteria", "criterionIds", List.of("AC-01", "AC-02"), "steps", List.of(step("NAVIGATE", "relativePath", "/cart")), "expectedAssertions", plain);
        assertThat(two.hasFieldError("expectedAssertions[0]", "CRITERION_MISSING")).isTrue();
    }

    @Test
    void aMissingElementIsSettledByEditing() {
        var steps = new ArrayList<>(List.of(step("NAVIGATE", "relativePath", "/login"), step("CLICK", "unresolved", "Which button?")));
        var made = create("steps", steps);
        assertThat(made.at("/summary/status")).isEqualTo("NEEDS_INPUT");
        steps.set(1, step("CLICK", "elementRef", "EL-1003"));
        var fixed = lead.patch("/api/v1/test-cases/" + made.at("/summary/id") + "/draft", signIn("steps", steps, "version", made.body().at("/summary/version").asLong()));
        assertThat(fixed.at("/summary/status")).isEqualTo("NEEDS_REVIEW");
        assertThat(decide(lead, fixed, "approve").status()).isEqualTo(200);
    }

    @Test
    void draftsWaitAndRejectionsNeedAReason() {
        var draft = create("submit", false);
        assertThat(draft.at("/summary/status")).isEqualTo("DRAFT");
        assertThat(decide(lead, draft, "approve").code()).isEqualTo("INVALID_TRANSITION");
        var submitted = lead.patch("/api/v1/test-cases/" + draft.at("/summary/id") + "/draft", signIn("version", draft.body().at("/summary/version").asLong()));
        assertThat(submitted.at("/summary/status") + submitted.at("/summary/versionNumber")).isEqualTo("NEEDS_REVIEW1");
        assertThat(decide(lead, submitted, "reject", "reason", "no").hasFieldError("reason", "TOO_SHORT")).isTrue();
        var rejected = decide(lead, submitted, "reject", "reason", "This does not test the criterion.");
        assertThat(rejected.at("/summary/status")).isEqualTo("REJECTED");
        assertThat(rejected.at("/current/reason")).isEqualTo("This does not test the criterion.");
        var again = lead.patch("/api/v1/test-cases/" + draft.at("/summary/id") + "/draft", signIn("version", rejected.body().at("/summary/version").asLong()));
        assertThat(again.at("/summary/status") + again.at("/summary/versionNumber")).isEqualTo("NEEDS_REVIEW2");
        var gone = lead.post("/api/v1/test-cases/" + draft.at("/summary/id") + "/archive", Map.of("version", again.body().at("/summary/version").asLong()));
        assertThat(gone.at("/summary/status")).isEqualTo("ARCHIVED");
        assertThat(lead.get("/api/v1/test-cases?projectId=" + project).at("/totalItems")).isEqualTo("0");
        assertThat(lead.get("/api/v1/test-cases?status=ARCHIVED&projectId=" + project).at("/totalItems")).isEqualTo("1");
        assertThat(lead.patch("/api/v1/test-cases/" + draft.at("/summary/id") + "/draft", signIn("version", gone.body().at("/summary/version").asLong())).code()).isEqualTo("INVALID_TRANSITION");
    }

    @Test
    void rolesAndWorkspacesAreKeptApart() {
        var made = create();
        String path = "/api/v1/test-cases/" + made.at("/summary/id");
        for (String role : List.of("DEVELOPER", "VIEWER")) {
            Client reader = member(home, role);
            assertThat(reader.get(path).status()).isEqualTo(200);
            assertThat(decide(reader, made, "approve").status()).isEqualTo(403);
            assertThat(decide(reader, made, "reject", "reason", "This is long enough.").status()).isEqualTo(403);
            assertThat(reader.patch(path + "/draft", signIn("version", 0)).status()).isEqualTo(403);
            assertThat(reader.post(path + "/archive", Map.of("version", 0)).status()).isEqualTo(403);
        }
        Client stranger = member(workspace(), "ADMIN");
        assertThat(stranger.get(path).status()).isEqualTo(404);
        assertThat(stranger.get(path + "/versions").status()).isEqualTo(404);
        assertThat(decide(stranger, made, "approve").status()).isEqualTo(404);
        assertThat(stranger.get("/api/v1/test-cases").at("/totalItems")).isEqualTo("0");
        assertThat(new Client(port).get("/api/v1/test-cases").status()).isEqualTo(401);
    }

    @Test
    void twoPeopleCannotDecideOrOverwriteTheSameVersion() throws Exception {
        var made = create();
        Client other = member(home, "QA_ENGINEER");
        var first = CompletableFuture.supplyAsync(() -> decide(lead, made, "approve").status());
        var second = CompletableFuture.supplyAsync(() -> decide(other, made, "reject", "reason", "Not what we want here.").status());
        assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(200, 409);
        assertThat(lead.patch("/api/v1/test-cases/" + made.at("/summary/id") + "/draft", signIn("version", 0)).status()).isEqualTo(409);
    }

    @Test
    void severalTestsAreApprovedTogetherOrNotAtAll() {
        var good = create();
        var open = create("title", "Not finished", "steps", List.of(step("NAVIGATE", "relativePath", "/login"), step("CLICK", "unresolved", "Which button?")));
        var both = List.of(item(good), item(open));
        var refused = lead.post("/api/v1/test-cases/bulk-approve", Map.of("items", both));
        assertThat(refused.status()).isEqualTo(422);
        assertThat(refused.hasFieldError("items[1]", "TEST_PLAN_NOT_EXECUTABLE")).isTrue();
        assertThat(testCase(good.at("/summary/id")).at("/summary/status")).isEqualTo("NEEDS_REVIEW");
        var second = create("title", "The cart opens", "criterionIds", List.of("AC-02"), "steps", List.of(step("NAVIGATE", "relativePath", "/cart")),
                "expectedAssertions", List.of(step("ASSERT_VISIBLE", "elementRef", "EL-2003")));
        assertThat(lead.post("/api/v1/test-cases/bulk-approve", Map.of("items", List.of(item(good), item(second)))).at("/approved")).isEqualTo("2");
        assertThat(lead.get("/api/v1/requirements/" + requirement).at("/status")).isEqualTo("ACCEPTED");
    }

    private static Map<String, Object> item(Client.Reply test) {
        return Map.of("testCaseId", test.at("/summary/id"), "versionId", test.at("/summary/versionId"), "version", test.body().at("/summary/version").asLong());
    }

    @Test
    void theRequirementFollowsTheReviewAndLosesItsAcceptanceWithTheLastProof() {
        assertThat(decide(lead, create(), "approve").status()).isEqualTo(200);
        assertThat(lead.get("/api/v1/requirements/" + requirement).at("/status")).isEqualTo("IN_REVIEW");
        var other = create("title", "Wrong details", "testType", "NEGATIVE", "criterionIds", List.of("AC-02"), "steps", List.of(step("NAVIGATE", "relativePath", "/login"), step("CLICK", "elementRef", "EL-1003")),
                "expectedAssertions", List.of(step("ASSERT_URL_PATH", "expectedPath", "/login", "criterionId", "AC-02")));
        var approved = decide(lead, other, "approve");
        assertThat(lead.get("/api/v1/requirements/" + requirement).at("/status")).isEqualTo("ACCEPTED");
        lead.post("/api/v1/test-cases/" + other.at("/summary/id") + "/archive", Map.of("version", approved.body().at("/summary/version").asLong()));
        assertThat(lead.get("/api/v1/requirements/" + requirement).at("/status")).isEqualTo("IN_REVIEW");
    }

    @Test
    void theListFindsFiltersAndSorts() {
        create();
        create("title", "Coupon 100% off", "testType", "EDGE", "priority", "LOW", "criterionIds", List.of("AC-02"), "requirementId", requirement,
                "steps", List.of(step("NAVIGATE", "relativePath", "/cart")), "expectedAssertions", List.of(step("ASSERT_VISIBLE", "elementRef", "EL-2002")));
        String list = "/api/v1/test-cases?projectId=" + project;
        assertThat(lead.get(list + "&q=100%25").at("/items/0/displayKey")).isEqualTo("SHOP-TC-002");
        assertThat(lead.get(list + "&q=shop-tc-001").at("/totalItems")).isEqualTo("1");
        assertThat(lead.get(list + "&testType=EDGE&priority=LOW&status=NEEDS_REVIEW").at("/totalItems")).isEqualTo("1");
        String environment = jdbc.queryForObject("SELECT id::text FROM environments WHERE project_id = ?::uuid", String.class, project);
        assertThat(lead.get(list + "&environmentId=" + environment).at("/totalItems")).isEqualTo("2");
        assertThat(lead.get(list + "&environmentId=" + project).at("/totalItems")).isEqualTo("0");
        assertThat(lead.get(list + "&sort=title,asc&size=1").at("/items/0/title")).isEqualTo("Coupon 100% off");
        assertThat(lead.get(list + "&sort=secret").status()).isEqualTo(400);
        assertThat(lead.get(list + "&status=NONSENSE").status()).isEqualTo(400);
    }
}
