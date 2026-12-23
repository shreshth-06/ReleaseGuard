package com.releaseguard.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.releaseguard.core.Client.Reply;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

class AccessMatrixIT extends RunSetup {

    private static final List<String> ROLES = List.of("ADMIN", "QA_LEAD", "QA_ENGINEER", "DEVELOPER", "VIEWER");

    private record Operation(String method, String path, Set<String> roles) {
        String name() {
            return method + " " + path;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Operation> contract() throws Exception {
        Map<String, Object> spec = new Yaml().load(Files.readString(Path.of("../../contracts/openapi/core-v1.yaml")));
        List<Operation> all = new ArrayList<>();
        ((Map<String, Map<String, Object>>) spec.get("paths")).forEach((path, methods) -> methods.forEach((method, value) -> {
            if (value instanceof Map<?, ?> operation && operation.get("x-status").equals("IMPLEMENTED") && !path.equals("/auth/login")) {
                all.add(new Operation(method.toUpperCase(), path, Set.copyOf((List<String>) operation.get("x-roles"))));
            }
        }));
        return all;
    }

    @Test
    void everyOperationIsClosedToNobodyTheWrongRoleAndOtherWorkspaces() throws Exception {
        var operations = contract();
        assertThat(operations).hasSizeGreaterThan(80);

        var seen = new Seen();
        String result = ended(seen);
        suggested(result, "APPLICATION_BUG", 0.9);
        String investigation = investigated(result).at("/summary/id");
        var bugBody = bug("resultId", result, "evidence", List.of());
        var made = lead.post("/api/v1/bugs", bugBody);
        assertThat(made.status()).as(made.body().toString()).isEqualTo(201);
        Map<String, Object> journeyBody = Map.of("stateKey", "signed-in", "steps", List.of(Map.of("action", "NAVIGATE", "relativePath", "/login"),
                Map.of("action", "CLICK", "element", Map.of("snapshotId", snapshot, "elementKey", "EL-1003"))));
        var journey = lead.post("/api/v1/environments/" + env + "/journeys", journeyBody);
        assertThat(journey.status()).as(journey.body().toString()).isEqualTo(201);
        Client admin = member(home, "ADMIN");
        Map<String, String> ids = new HashMap<>(Map.of("id", home.toString(), "memberId", admin.get("/api/v1/workspaces/" + home + "/members").body().at("/items/0/id").asString(""),
                "projectId", project, "environmentId", env, "journeyId", journey.at("/id"), "discoveryId", snapshot, "requirementId", requirement,
                "jobId", generated("").at("/id"), "testCaseId", testCaseId, "versionId", approved));
        if (ids.get("memberId").isEmpty()) {
            ids.put("memberId", jdbc.queryForObject("SELECT id::text FROM workspace_memberships WHERE workspace_id = ? LIMIT 1", String.class, home));
        }
        ids.putAll(Map.of("runId", jdbc.queryForObject("SELECT test_run_id::text FROM test_run_cases WHERE id = ?::uuid", String.class, result), "resultId", result,
                "artifactId", jdbc.queryForObject("SELECT id::text FROM artifacts WHERE test_run_case_id = ?::uuid LIMIT 1", String.class, result),
                "investigationId", investigation, "bugId", made.at("/summary/id")));
        var test = signIn();
        var newTest = new HashMap<>(test);
        newTest.putAll(Map.of("projectId", project, "environmentId", env, "requirementId", requirement));
        test.put("version", 0);
        Map<String, Object> place = Map.of("name", "QA", "baseUrl", "http://buggyshop:3001", "allowedRoutePrefixes", List.of("/login"), "healthCheckPath", "/health", "browser", "CHROMIUM", "credentialRefs", Map.of());
        List<Map<String, Object>> criteria = List.of(Map.of("description", "Valid details sign the shopper in."));
        var bugEdit = bug("version", 0);
        Map<String, Object> bodies = new HashMap<>();
        bodies.put("POST /auth/password", Map.of("currentPassword", "not-the-password", "newPassword", "another-long-password"));
        bodies.put("POST /auth/workspace", Map.of("workspaceId", home.toString()));
        bodies.put("POST /workspaces/{id}/members", Map.of("email", "new@releaseguard.example", "displayName", "New person", "role", "VIEWER"));
        bodies.put("PATCH /workspaces/{id}/members/{memberId}", Map.of("role", "VIEWER"));
        bodies.put("POST /projects", Map.of("projectKey", "NEW", "name", "New", "description", "", "initialEnvironment", place));
        bodies.put("PATCH /projects/{projectId}", Map.of("name", "Taken over", "version", 0));
        bodies.put("POST /projects/{projectId}/environments", place);
        bodies.put("PATCH /environments/{environmentId}", Map.of("status", "DISABLED", "version", 0));
        bodies.put("POST /environments/{environmentId}/journeys", journeyBody);
        bodies.put("PATCH /journeys/{journeyId}", journeyBody);
        bodies.put("POST /journeys/{journeyId}/approve", Map.of("version", 0));
        bodies.put("POST /requirements", Map.of("projectId", project, "title", "A planted one", "description", "A registered shopper signs in with email.", "priority", "LOW", "acceptanceCriteria", criteria, "markReady", false));
        bodies.put("PATCH /requirements/{requirementId}", Map.of("title", "Taken over", "version", 0));
        bodies.put("POST /requirements/{requirementId}/generate-tests", request(""));
        bodies.put("POST /test-cases", newTest);
        bodies.put("PATCH /test-cases/{testCaseId}/draft", test);
        bodies.put("POST /test-cases/{testCaseId}/versions/{versionId}/approve", Map.of("version", 0));
        bodies.put("POST /test-cases/{testCaseId}/versions/{versionId}/reject", Map.of("version", 0, "reason", "It is not wanted here."));
        bodies.put("POST /test-cases/{testCaseId}/archive", Map.of("version", 0));
        bodies.put("POST /test-cases/bulk-approve", Map.of("items", List.of(Map.of("testCaseId", testCaseId, "versionId", approved, "version", 0))));
        bodies.put("POST /test-runs", request());
        bodies.put("POST /investigations/{investigationId}/review", Map.of("version", 0, "causeConfirmed", false));
        bodies.put("POST /investigations/{investigationId}/dismiss", Map.of("version", 0, "reason", "It is not a real failure."));
        bodies.put("POST /investigations/{investigationId}/create-bug", bug());
        bodies.put("POST /bugs", bugBody);
        bodies.put("PATCH /bugs/{bugId}", bugEdit);
        bodies.put("POST /bugs/{bugId}/transitions", Map.of("version", 0, "status", "IN_PROGRESS"));
        bodies.put("POST /bugs/{bugId}/notes", Map.of("text", "A note"));
        bodies.put("POST /bugs/{bugId}/fix-verifications", Map.of("version", 0, "runId", ids.get("runId"), "outcome", "UNRESOLVED", "note", "It cannot be decided yet."));
        bodies.put("POST /regression/runs", Map.of("requirementId", requirement, "environmentId", env, "testCaseVersionIds", List.of(approved)));
        bodies.put("PATCH /settings/workspace", Map.of("name", "Taken over", "timezone", "UTC", "runTimeoutMinutes", 5, "stepTimeoutSeconds", 5, "version", 0));

        Map<String, Client> people = new HashMap<>();
        for (String role : ROLES) {
            people.put(role, member(home, role));
        }
        Client stranger = member(workspace(), "ADMIN");
        Map<String, Integer> before = counts();
        List<String> wrong = new ArrayList<>();
        int refusals = 0;
        int foreign = 0;
        for (var o : operations) {
            String path = "/api/v1" + o.path();
            for (var id : ids.entrySet()) {
                path = path.replace("{" + id.getKey() + "}", id.getValue());
            }
            if (o.path().equals("/regression/recommendations")) {
                path += "?environmentId=" + env + "&requirementId=" + requirement;
            }
            assertThat(path).doesNotContain("{");
            Object body = bodies.get(o.name());
            Client nobody = new Client(port);
            int closed = ask(nobody, o, path, body).status();
            if (closed != 401) {
                wrong.add("nobody: " + o.name() + " " + closed);
            }
            for (String role : ROLES) {
                if (!o.roles().contains(role)) {
                    refusals++;
                    int status = ask(people.get(role), o, path, body).status();
                    if (status != 403) {
                        wrong.add(role + ": " + o.name() + " " + status);
                    }
                }
            }
            boolean names = ids.values().stream().anyMatch(path::contains) || body != null && ids.values().stream().anyMatch(body.toString()::contains);
            if (names) {
                foreign++;
                var answer = ask(stranger, o, path, body);
                if (answer.status() != 404) {
                    wrong.add("other workspace: " + o.name() + " " + answer.status() + " " + answer.code());
                }
            } else if (o.method().equals("GET")) {
                var answer = ask(stranger, o, path, null);
                if (answer.status() != 200 || ids.values().stream().anyMatch(answer.raw().body()::contains)) {
                    wrong.add("other workspace: " + o.name() + " " + answer.status() + " shows something of this one");
                }
            }
        }
        assertThat(wrong).isEmpty();
        assertThat(refusals).isGreaterThan(60);
        assertThat(foreign).isGreaterThan(50);
        assertThat(counts()).as("nothing was written by a refused request").isEqualTo(before);
        System.out.printf("Access matrix: %d operations, %d wrong-role and %d other-workspace requests refused%n", operations.size(), refusals, foreign);
    }

    private static Reply ask(Client person, Operation o, String path, Object body) {
        person.key = UUID.randomUUID().toString();
        return person.send(o.method(), path, body);
    }

    private Map<String, Integer> counts() {
        Map<String, Integer> counts = new HashMap<>();
        for (String table : List.of("projects", "environments", "environment_versions", "requirements", "requirement_versions", "discovery_journeys", "worker_tasks", "generation_jobs", "test_cases", "test_case_versions",
                "test_runs", "failure_classifications", "investigations", "bug_reports", "bug_notes", "bug_status_history", "regression_runs", "fix_verifications", "workspace_memberships")) {
            counts.put(table, jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class));
        }
        return counts;
    }
}
