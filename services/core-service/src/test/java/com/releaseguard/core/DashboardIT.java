package com.releaseguard.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.releaseguard.core.Client.Reply;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DashboardIT extends RunSetup {

    private static Reply summary(Client person, String query) {
        var reply = person.get("/api/v1/dashboard/summary" + query);
        assertThat(reply.status()).as(reply.body().toString()).isEqualTo(200);
        return reply;
    }

    @Test
    void anEmptyWorkspaceShowsZerosAndNoRate() {
        var empty = summary(member(workspace(), "VIEWER"), "");
        for (String total : List.of("projects", "environments", "requirements", "testCases", "bugs", "failures", "flaky")) {
            assertThat(empty.body().path(total).path("total").asInt()).as(total).isZero();
        }
        assertThat(empty.body().at("/runs/passRate").isNull() && empty.body().at("/results/passRate").isNull()).isTrue();
        assertThat(empty.body().path("trend")).hasSize(30).allMatch(d -> d.path("passed").asInt() + d.path("failed").asInt() + d.path("error").asInt() == 0);
        assertThat(empty.body().path("recentRuns").size() + empty.body().path("health").size()).isZero();
    }

    @Test
    void everyNumberComesFromStoredRecords() throws Exception {
        var before = summary(lead, "");
        assertThat(before.at("/projects/total") + before.at("/environments/total") + before.at("/requirements/total") + before.at("/requirements/withApprovedTest") + before.at("/testCases/approved")).isEqualTo("11111");
        assertThat(before.body().at("/health/0/passRate").isNull() && before.body().at("/health/0/lastRun").isNull()).isTrue();
        create("title", "A second test that nobody approved");

        failed("PASSED", "1.0.0+none");
        failed("PASSED", "1.0.0+none");
        String first = ended(new Seen());
        suggested(first, "APPLICATION_BUG", 0.71);
        String second = ended(new Seen());
        suggested(second, "UNKNOWN", 0.3);
        String third = failed("TIMED_OUT", "1.0.0+none");
        String error = failed("ERROR", "1.0.0+none");
        started();
        var done = investigated(first);
        var made = lead.post("/api/v1/bugs", bug("resultId", first));
        assertThat(made.status()).isEqualTo(201);

        var now = summary(lead, "");
        assertThat(now.body().at("/testCases/total").asInt() + "/" + now.at("/testCases/approved") + "/" + now.at("/testCases/toReview")).isEqualTo("2/1/1");
        assertThat(now.body().at("/runs/counts").toString()).isEqualTo("{\"total\":7,\"queued\":1,\"running\":0,\"passed\":2,\"failed\":3,\"error\":1,\"timedOut\":0,\"cancelled\":0,\"regression\":0}");
        assertThat(now.at("/runs/passRate")).isEqualTo("40.0");
        assertThat(now.body().at("/results/counts").toString())
                .isEqualTo("{\"total\":7,\"waiting\":1,\"passed\":2,\"failed\":2,\"timedOut\":1,\"error\":1,\"skipped\":0,\"cancelled\":0,\"passedOnRetry\":0}");
        assertThat(now.at("/results/passRate")).isEqualTo("40.0");
        assertThat(now.body().at("/failures/total").asInt()).isEqualTo(4);
        assertThat(now.body().at("/failures/categories").toString()).isEqualTo("[{\"category\":\"APPLICATION_BUG\",\"count\":1},{\"category\":\"UNKNOWN\",\"count\":1}]");
        assertThat(now.body().at("/failures/notClassified").asInt()).isEqualTo(2);
        assertThat(now.at("/flaky/total")).isEqualTo("0");
        assertThat(now.at("/investigationsToReview")).isEqualTo("1");
        assertThat(now.at("/bugs/open") + now.at("/bugs/total") + now.at("/bugs/fixNotVerified")).isEqualTo("110");
        var today = now.body().path("trend").get(29);
        assertThat(today.path("day").asString()).isEqualTo(LocalDate.now(ZoneOffset.UTC).toString());
        assertThat(today.path("passed").asInt() + "/" + today.path("failed").asInt() + "/" + today.path("error").asInt()).isEqualTo("2/3/1");
        assertThat(now.body().path("recentRuns")).hasSize(5);
        assertThat(now.at("/health/0/runs") + now.at("/health/0/passed") + now.at("/health/0/failed") + now.at("/health/0/lastRun/status")).isEqualTo("723QUEUED");

        var runs = lead.get("/api/v1/test-runs");
        assertThat(runs.at("/totalItems")).isEqualTo(now.at("/runs/counts/total"));
        assertThat(runs.at("/counts/FAILED") + runs.at("/counts/PASSED")).isEqualTo(now.at("/runs/counts/failed") + now.at("/runs/counts/passed"));
        assertThat(lead.get("/api/v1/bugs?status=OPEN").at("/totalItems")).isEqualTo(now.at("/bugs/open"));
        assertThat(lead.get("/api/v1/investigations?status=READY_FOR_REVIEW").at("/totalItems")).isEqualTo(now.at("/investigationsToReview"));
        assertThat(lead.get("/api/v1/test-cases?status=APPROVED").at("/totalItems")).isEqualTo(now.at("/testCases/approved"));
        assertThat(third + error).isNotBlank();

        assertThat(now.body().path("confirmedCauses")).isEmpty();
        lead.post("/api/v1/investigations/" + done.at("/summary/id") + "/review", Map.of("version", done.body().at("/summary/version").asLong(), "causeConfirmed", true, "category", "ENVIRONMENT_FAILURE",
                "conclusion", "The test server had no database."));
        var after = summary(lead, "");
        assertThat(after.body().path("confirmedCauses").toString()).isEqualTo("[{\"category\":\"ENVIRONMENT_FAILURE\",\"count\":1}]");
        assertThat(after.body().at("/failures/categories")).isEqualTo(now.body().at("/failures/categories"));
        assertThat(after.at("/investigationsToReview")).isEqualTo("0");
    }

    @Test
    void theFiltersApplyToEveryNumber() {
        String old = failed("PASSED", "1.0.0+none");
        failed("FAILED", "1.0.0+none");
        jdbc.execute("ALTER TABLE test_runs DISABLE TRIGGER test_run_is_permanent");
        jdbc.update("UPDATE test_runs SET queued_at = now() - interval '40 days' WHERE id = ?::uuid", old);
        jdbc.execute("ALTER TABLE test_runs ENABLE TRIGGER test_run_is_permanent");
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        var all = summary(lead, "");
        assertThat(all.at("/results/counts/passed") + all.at("/results/counts/failed")).isEqualTo("11");
        assertThat(all.body().path("trend").valueStream().mapToInt(d -> d.path("passed").asInt()).sum()).isZero();
        var week = summary(lead, "?from=" + today.minusDays(6) + "&to=" + today);
        assertThat(week.at("/results/counts/passed") + week.at("/results/counts/failed") + week.at("/runs/counts/total") + week.at("/health/0/runs")).isEqualTo("0111");
        assertThat(week.body().path("trend")).hasSize(7);
        var past = summary(lead, "?to=" + today.minusDays(30));
        assertThat(past.at("/results/counts/passed") + past.at("/results/counts/failed") + past.at("/requirements/total") + past.at("/testCases/total")).isEqualTo("1000");
        assertThat(past.body().path("trend").valueStream().mapToInt(d -> d.path("passed").asInt()).sum()).isEqualTo(1);

        var second = lead.post("/api/v1/projects", Map.of("projectKey", "BLOG", "name", "Blog", "description", "Another one", "initialEnvironment", Map.of("name", "QA", "baseUrl", "http://buggyshop:3001",
                "allowedRoutePrefixes", List.of("/login"), "healthCheckPath", "/health", "browser", "CHROMIUM", "credentialRefs", Map.of())));
        assertThat(second.status()).isEqualTo(201);
        assertThat(summary(lead, "").at("/projects/total")).isEqualTo("2");
        for (String query : List.of("?projectId=" + second.at("/id"), "?environment=QA")) {
            var other = summary(lead, query);
            assertThat(other.at("/projects/total") + other.at("/environments/total") + other.at("/requirements/total") + other.at("/testCases/total") + other.at("/runs/counts/total") + other.at("/results/counts/total")
                    + other.at("/failures/total") + other.at("/bugs/total") + other.body().path("recentRuns").size() + other.body().path("health").size()).as(query).isEqualTo("1100000001");
        }
        assertThat(summary(lead, "?environment=STAGING&projectId=" + project).at("/runs/counts/total")).isEqualTo("2");
        assertThat(lead.get("/api/v1/dashboard/summary?environment=PRODUCTION&from=soon").body().path("fieldErrors")).hasSize(2);
        assertThat(lead.get("/api/v1/dashboard/summary?from=2026-02-02&to=2026-02-01").hasFieldError("to", "INVALID_VALUE")).isTrue();
    }

    private String flaky(String query) {
        var found = summary(lead, query).body().path("flaky");
        var test = found.at("/tests/0");
        return found.path("total").asInt() == 0 ? "no" : test.path("passes") + "/" + test.path("failures") + "/" + test.path("comparableRuns") + "/" + test.path("riskScore");
    }

    private void ran(String outcomes, String build) {
        outcomes.chars().forEach(o -> failed(o == 'P' ? "PASSED" : o == 'F' ? "FAILED" : o == 'T' ? "TIMED_OUT" : "ERROR", build));
    }

    @Test
    void flakyTestsFollowTheLatestTenComparableRuns() {
        ran("PPPF", "1.0.0");
        assertThat(flaky("")).as("four runs are too few").isEqualTo("no");
        ran("E", "1.0.0");
        assertThat(flaky("")).as("an error says nothing about the test").isEqualTo("no");
        ran("P", "1.0.0");
        assertThat(flaky("")).as("the fifth run passed, and no new failure is needed").isEqualTo("4/1/5/0.45");
        ran("PPPPPPPP", "1.0.0");
        assertThat(flaky("")).as("the failure is the tenth").isEqualTo("9/1/10/0.16");
        ran("P", "1.0.0");
        assertThat(flaky("")).as("the failure is the eleventh").isEqualTo("no");
    }

    @Test
    void flakyTestsAreForgottenUnderNewConditions() {
        ran("PFPTP", "1.0.0");
        assertThat(flaky("")).isEqualTo("3/2/5/0.9");
        assertThat(flaky("?to=" + LocalDate.now(ZoneOffset.UTC).minusDays(1)) + flaky("?environment=QA")).as("the filters count here too").isEqualTo("nono");
        assertThat(summary(member(workspace(), "VIEWER"), "").at("/flaky/total")).isEqualTo("0");
        ran("P", "2.0.0");
        assertThat(flaky("")).as("another build is not comparable").isEqualTo("no");
        ran("FPPF", "2.0.0");
        assertThat(flaky("")).isEqualTo("3/2/5/0.78");
        ran("P", null);
        assertThat(flaky("")).as("an unknown build is not comparable").isEqualTo("no");
    }

    @Test
    void anotherWorkspaceSeesNothingOfThisOne() {
        failed("FAILED", "1.0.0+none");
        Client stranger = member(workspace(), "ADMIN");
        var theirs = summary(stranger, "");
        assertThat(theirs.at("/runs/counts/total") + theirs.at("/projects/total") + theirs.at("/testCases/total") + theirs.body().path("recentRuns").size()).isEqualTo("0000");
        assertThat(stranger.get("/api/v1/dashboard/summary?projectId=" + project).status()).isEqualTo(404);
        assertThat(new Client(port).get("/api/v1/dashboard/summary").status()).isEqualTo(401);
        var made = lead.post("/api/v1/bugs", bug("projectId", project));
        Map<String, Object> body = new HashMap<>(Map.of("version", 0, "status", "IN_PROGRESS"));
        lead.post("/api/v1/bugs/" + made.at("/summary/id") + "/transitions", body);
        body.putAll(Map.of("version", 1, "status", "RESOLVED", "note", "Fixed in the session code."));
        assertThat(lead.post("/api/v1/bugs/" + made.at("/summary/id") + "/transitions", body).status()).isEqualTo(200);
        assertThat(summary(lead, "").at("/bugs/fixNotVerified")).isEqualTo("1");
        assertThat(UUID.fromString(made.at("/summary/id"))).isNotNull();
    }
}
