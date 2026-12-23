package com.releaseguard.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

class ProjectsIT extends IntegrationTest {

    private static final String PASSWORD = "synthetic-test-password";
    @Value("${local.server.port}")
    int port;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    StringRedisTemplate redis;
    UUID home;
    UUID other;
    Client lead;

    @BeforeEach
    void workspaces() {
        redis.delete(redis.keys("login:*"));
        home = workspace();
        other = workspace();
        lead = member(home, "QA_LEAD");
    }

    private UUID workspace() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces (id, name, slug, timezone, created_at, updated_at) VALUES (?, 'Team', ?, 'UTC', now(), now())",
                id, id.toString());
        return id;
    }

    private Client member(UUID workspace, String role) {
        UUID user = UUID.randomUUID();
        String email = user + "@releaseguard.example";
        jdbc.update("INSERT INTO users (id, email, display_name, password_hash, status, created_at, updated_at) VALUES (?, ?, ?, ?, 'ACTIVE', now(), now())",
                user, email, role, Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8().encode(PASSWORD));
        jdbc.update("INSERT INTO workspace_memberships (id, workspace_id, user_id, role, status, created_at, updated_at) VALUES (?, ?, ?, ?, 'ACTIVE', now(), now())",
                UUID.randomUUID(), workspace, user, role);
        Client client = new Client(port);
        assertThat(client.login(email, PASSWORD).status()).isEqualTo(200);
        return client;
    }

    private static Map<String, Object> project(String key, String name) {
        return new HashMap<>(Map.of("projectKey", key, "name", name, "description", "Demo shop",
                "initialEnvironment", environment("QA")));
    }

    private static Map<String, Object> environment(String name) {
        return new HashMap<>(Map.of("name", name, "baseUrl", "http://buggyshop:3001", "allowedRoutePrefixes",
                List.of("/login", "/products", "/cart", "/checkout", "/register"), "healthCheckPath", "/health",
                "browser", "CHROMIUM", "credentialRefs", Map.of("QA_PASSWORD", "env:RG_QA_PASSWORD")));
    }

    private static Map<String, Object> requirement(String projectId) {
        return new HashMap<>(Map.of("projectId", projectId, "title", "Checkout discount calculation",
                "description", "As a customer, I want a valid coupon to be applied once so that the total is correct.",
                "priority", "HIGH", "tags", List.of("Checkout", "cart", " Check Out "),
                "acceptanceCriteria", List.of(
                        Map.of("description", "A valid SAVE10 coupon applies a 10 percent discount once."),
                        Map.of("description", "The final total equals subtotal minus the single discount."),
                        Map.of("description", "An invalid coupon displays an error and does not change the total."))));
    }

    private String created(Client.Reply reply) {
        assertThat(reply.status()).as(reply.raw().body()).isEqualTo(201);
        return reply.at("/id");
    }

    @Test
    void createsTheExampleProject() {
        var reply = lead.post("/api/v1/projects", project(" buggyshop ", " BuggyShop "));
        String id = created(reply);
        assertThat(reply.at("/projectKey")).isEqualTo("BUGGYSHOP");
        assertThat(reply.at("/name")).isEqualTo("BuggyShop");
        assertThat(reply.at("/owner/displayName")).isEqualTo("QA_LEAD");
        assertThat(reply.at("/environments/0/baseUrl")).isEqualTo("http://buggyshop:3001");
        assertThat(reply.at("/environments/0/configurationVersion")).isEqualTo("1");
        assertThat(lead.get("/api/v1/projects/" + id).body()).isEqualTo(reply.body());
        assertThat(lead.get("/api/v1/audit-events?projectId=" + id).raw().body())
                .contains("PROJECT_CREATED", "ENVIRONMENT_CREATED");
    }

    @Test
    void onlyLeadsAndAdministratorsChangeProjects() {
        String id = created(lead.post("/api/v1/projects", project("SHOP", "Shop")));
        String env = lead.get("/api/v1/projects/" + id).at("/environments/0/id");
        for (String role : List.of("QA_ENGINEER", "DEVELOPER", "VIEWER")) {
            Client person = member(home, role);
            assertThat(person.post("/api/v1/projects", project("NEW", "New")).status()).as(role).isEqualTo(403);
            assertThat(person.patch("/api/v1/projects/" + id, Map.of("name", "Taken", "version", 0)).status()).isEqualTo(403);
            assertThat(person.post("/api/v1/projects/" + id + "/archive", null).status()).isEqualTo(403);
            assertThat(person.post("/api/v1/projects/" + id + "/environments", environment("STAGING")).status()).isEqualTo(403);
            assertThat(person.patch("/api/v1/environments/" + env, Map.of("status", "DISABLED", "version", 0)).status()).isEqualTo(403);
            assertThat(person.get("/api/v1/projects/" + id).status()).isEqualTo(200);
        }
    }

    @Test
    void viewersDoNotSeeInternalAddresses() {
        String id = created(lead.post("/api/v1/projects", project("SHOP", "Shop")));
        Client viewer = member(home, "VIEWER");
        for (String path : List.of("", "/" + id, "/" + id + "/environments")) {
            assertThat(viewer.get("/api/v1/projects" + path).raw().body()).contains("/products")
                    .doesNotContain("buggyshop:3001").doesNotContain("RG_QA_PASSWORD");
        }
    }

    @Test
    void otherWorkspacesSeeNothing() {
        String project = created(lead.post("/api/v1/projects", project("SHOP", "Shop")));
        String env = lead.get("/api/v1/projects/" + project).at("/environments/0/id");
        String requirement = created(lead.post("/api/v1/requirements", requirement(project)));
        Client stranger = member(other, "ADMIN");
        for (String path : List.of("/projects/" + project, "/projects/" + project + "/environments",
                "/environments/" + env, "/requirements/" + requirement, "/requirements/" + requirement + "/versions",
                "/workspaces/" + home + "/members")) {
            assertThat(stranger.get("/api/v1" + path).status()).as(path).isEqualTo(404);
        }
        assertThat(stranger.patch("/api/v1/projects/" + project, Map.of("name", "Taken", "version", 0)).status()).isEqualTo(404);
        assertThat(stranger.post("/api/v1/projects/" + project + "/archive", null).status()).isEqualTo(404);
        assertThat(stranger.post("/api/v1/projects/" + project + "/environments", environment("STAGING")).status()).isEqualTo(404);
        assertThat(stranger.patch("/api/v1/environments/" + env, Map.of("status", "DISABLED", "version", 0)).status()).isEqualTo(404);
        assertThat(stranger.post("/api/v1/requirements", requirement(project)).status()).isEqualTo(404);
        assertThat(stranger.patch("/api/v1/requirements/" + requirement, Map.of("title", "Taken over", "version", 0)).status()).isEqualTo(404);
        assertThat(stranger.post("/api/v1/requirements/" + requirement + "/mark-ready", null).status()).isEqualTo(404);
        assertThat(stranger.send("DELETE", "/api/v1/requirements/" + requirement, null).status()).isEqualTo(404);
        assertThat(stranger.post("/api/v1/auth/workspace", Map.of("workspaceId", home)).status()).isEqualTo(404);
        for (String path : List.of("/projects", "/requirements", "/requirements?projectId=" + project,
                "/audit-events?projectId=" + project, "/audit-events?entityId=" + requirement)) {
            assertThat(stranger.get("/api/v1" + path).at("/totalItems")).as(path).isEqualTo("0");
        }
        var seen = stranger.get("/api/v1/audit-events");
        assertThat(seen.at("/totalItems")).isEqualTo("1");
        assertThat(seen.at("/items/0/action")).isEqualTo("SIGNED_IN");
        assertThat(seen.at("/items/0/entityId")).isEqualTo(stranger.get("/api/v1/auth/me").at("/user/id"));
        var member = UUID.fromString(lead.get("/api/v1/auth/me").at("/user/id"));
        var stolen = project("THEIRS", "Theirs");
        stolen.put("ownerUserId", member);
        assertThat(stranger.post("/api/v1/projects", stolen).hasFieldError("ownerUserId", "INVALID_VALUE")).isTrue();
    }

    @Test
    void prohibitedTargetsAreRefusedAndNothingIsSaved() {
        var body = project("SHOP", "Shop");
        var target = environment("QA");
        target.put("baseUrl", "http://169.254.169.254");
        target.put("credentialRefs", Map.of("QA_PASSWORD", "hunter2-real-password"));
        body.put("initialEnvironment", target);
        var reply = lead.post("/api/v1/projects", body);
        assertThat(reply.status()).isEqualTo(400);
        assertThat(reply.hasFieldError("initialEnvironment.baseUrl", "IP_NOT_ALLOWED")).isTrue();
        assertThat(reply.hasFieldError("initialEnvironment.credentialRefs", "REFERENCE_INVALID")).isTrue();
        assertThat(reply.raw().body()).doesNotContain("hunter2");
        target.put("credentialRefs", Map.of("KEY", "env:POSTGRES_PASSWORD"));
        assertThat(lead.post("/api/v1/projects", body).hasFieldError("initialEnvironment.credentialRefs", "REFERENCE_INVALID")).isTrue();
        assertThat(lead.get("/api/v1/projects").at("/totalItems")).isEqualTo("0");
    }

    @Test
    void namesAndKeysAreUniqueEvenWhenCreatedTogether() {
        created(lead.post("/api/v1/projects", project("SHOP", "Shop")));
        assertThat(lead.post("/api/v1/projects", project("SHOP2", "sHOP")).hasFieldError("name", "DUPLICATE")).isTrue();
        assertThat(lead.post("/api/v1/projects", project("shop", "Shop two")).hasFieldError("projectKey", "DUPLICATE")).isTrue();
        var statuses = IntStream.range(0, 8).mapToObj(i -> CompletableFuture.supplyAsync(
                () -> lead.post("/api/v1/projects", project("RACE", "Race")).status())).map(CompletableFuture::join).toList();
        assertThat(statuses).filteredOn(s -> s == 201).hasSize(1);
        assertThat(statuses).filteredOn(s -> s == 409).hasSize(7);
        created(member(other, "ADMIN").post("/api/v1/projects", project("SHOP", "Shop")));
    }

    @Test
    void editingAndArchiving() {
        String id = created(lead.post("/api/v1/projects", project("SHOP", "Shop")));
        String path = "/api/v1/projects/" + id;
        assertThat(lead.patch(path, Map.of("name", "Shop two", "version", 0)).at("/name")).isEqualTo("Shop two");
        assertThat(lead.patch(path, Map.of("name", "Shop three", "version", 0)).code()).isEqualTo("STALE_UPDATE");
        assertThat(lead.patch(path, Map.of("name", "Shop three")).hasFieldError("version", "REQUIRED")).isTrue();
        assertThat(lead.patch(path, Map.of("projectKey", "OTHER", "version", 1)).hasFieldError("projectKey", "NOT_EDITABLE")).isTrue();
        String requirement = created(lead.post("/api/v1/requirements", requirement(id)));
        String env = lead.get(path).at("/environments/0/id");
        assertThat(lead.post(path + "/archive", null).at("/status")).isEqualTo("ARCHIVED");
        assertThat(lead.post(path + "/archive", null).code()).isEqualTo("INVALID_TRANSITION");
        assertThat(lead.patch(path, Map.of("name", "X name", "version", 2)).code()).isEqualTo("PROJECT_ARCHIVED");
        assertThat(lead.patch("/api/v1/environments/" + env, Map.of("version", 0)).code()).isEqualTo("PROJECT_ARCHIVED");
        assertThat(lead.post("/api/v1/requirements", requirement(id)).code()).isEqualTo("PROJECT_ARCHIVED");
        assertThat(lead.post("/api/v1/requirements/" + requirement + "/mark-ready", null).code()).isEqualTo("PROJECT_ARCHIVED");
        assertThat(lead.get("/api/v1/requirements/" + requirement).status()).isEqualTo(200);
        assertThat(lead.post(path + "/restore", null).at("/status")).isEqualTo("ACTIVE");
        created(lead.post("/api/v1/requirements", requirement(id)));
    }

    @Test
    void environmentChangesKeepEveryConfiguration() {
        String id = created(lead.post("/api/v1/projects", project("SHOP", "Shop")));
        assertThat(lead.post("/api/v1/projects/" + id + "/environments", environment("QA")).code()).isEqualTo("DUPLICATE");
        assertThat(lead.post("/api/v1/projects/" + id + "/environments", environment("PRODUCTION"))
                .hasFieldError("name", "INVALID_VALUE")).isTrue();
        String env = created(lead.post("/api/v1/projects/" + id + "/environments", environment("STAGING")));
        String path = "/api/v1/environments/" + env;
        var changed = lead.patch(path, Map.of("allowedRoutePrefixes", List.of("/products"), "healthCheckPath", "", "version", 0));
        assertThat(changed.at("/configurationVersion")).isEqualTo("2");
        assertThat(changed.body().path("healthCheckPath").isNull()).isTrue();
        assertThat(lead.patch(path, Map.of("status", "DISABLED", "version", 1)).at("/configurationVersion")).isEqualTo("2");
        assertThat(lead.patch(path, Map.of("status", "CONNECTION_ERROR", "version", 2)).hasFieldError("status", "INVALID_VALUE")).isTrue();
        assertThat(jdbc.queryForList("SELECT allowed_route_prefixes->>0 FROM environment_versions WHERE environment_id = ? "
                + "ORDER BY configuration_version", String.class, UUID.fromString(env))).containsExactly("/login", "/products");
    }

    @Test
    void requirementsKeepRevisionsAndCriterionIds() {
        String project = created(lead.post("/api/v1/projects", project("SHOP", "Shop")));
        Client developer = member(home, "DEVELOPER");
        var first = developer.post("/api/v1/requirements", requirement(project));
        String path = "/api/v1/requirements/" + created(first);
        assertThat(first.at("/displayKey")).isEqualTo("SHOP-REQ-001");
        assertThat(first.at("/status")).isEqualTo("DRAFT");
        assertThat(first.body().path("tags").toString()).isEqualTo("[\"checkout\",\"cart\",\"check-out\"]");
        assertThat(keys(first)).containsExactly("AC-01", "AC-02", "AC-03");
        assertThat(developer.post(path + "/mark-ready", null).at("/status")).isEqualTo("READY_FOR_GENERATION");
        assertThat(developer.post(path + "/mark-ready", null).code()).isEqualTo("INVALID_TRANSITION");
        assertThat(developer.send("DELETE", path, null).code()).isEqualTo("INVALID_TRANSITION");

        var edit = developer.patch(path, Map.of("version", 1, "acceptanceCriteria", List.of(
                Map.of("key", "AC-03", "description", "An invalid coupon shows an error."),
                Map.of("key", "AC-01", "description", "A valid SAVE10 coupon applies a 10 percent discount once."),
                Map.of("description", "The coupon field is empty after an order."))));
        assertThat(keys(edit)).containsExactly("AC-03", "AC-01", "AC-04");
        assertThat(edit.at("/revision")).isEqualTo("2");
        assertThat(edit.at("/status")).isEqualTo("DRAFT");
        assertThat(developer.patch(path, Map.of("version", 2, "acceptanceCriteria",
                List.of(Map.of("key", "AC-02", "description", "Brought back by hand.")))).hasFieldError("acceptanceCriteria[0].key", "UNKNOWN_CRITERION")).isTrue();
        assertThat(developer.patch(path, Map.of("version", 1, "title", "Older title")).code()).isEqualTo("STALE_UPDATE");
        assertThat(developer.patch(path, Map.of("version", 2)).at("/revision")).isEqualTo("2");

        var revisions = developer.get(path + "/versions");
        assertThat(revisions.at("/totalItems")).isEqualTo("2");
        assertThat(revisions.at("/items/1/acceptanceCriteria/1/key")).isEqualTo("AC-02");
        assertThat(developer.get("/api/v1/audit-events?entityId=" + first.at("/id")).raw().body())
                .contains("REQUIREMENT_CREATED", "REQUIREMENT_READY", "REQUIREMENT_REVISED");
        assertThat(developer.send("DELETE", path, null).status()).isEqualTo(204);
        assertThat(developer.get(path).status()).isEqualTo(404);
        assertThat(developer.post("/api/v1/requirements", requirement(project)).at("/displayKey")).isEqualTo("SHOP-REQ-002");
        assertThat(member(home, "VIEWER").post("/api/v1/requirements", requirement(project)).status()).isEqualTo(403);
    }

    private static List<String> keys(Client.Reply reply) {
        return reply.body().path("acceptanceCriteria").valueStream().map(c -> c.path("key").asString()).toList();
    }

    @Test
    void requirementLimits() {
        String project = created(lead.post("/api/v1/projects", project("SHOP", "Shop")));
        Map<String, Object> wrong = new HashMap<>(Map.of("title", "Four", "description", " ".repeat(40), "priority", "URGENT",
                "acceptanceCriteria", List.of(Map.of("description", "abc")), "tags", List.of("!!!"),
                "sourceReference", "javascript:alert(1)"));
        var reply = lead.post("/api/v1/requirements", wrong);
        assertThat(reply.status()).isEqualTo(400);
        for (String[] e : new String[][]{{"projectId", "REQUIRED"}, {"title", "TOO_SHORT"}, {"description", "REQUIRED"},
                {"priority", "INVALID_VALUE"}, {"acceptanceCriteria[0].description", "TOO_SHORT"}, {"tags", "INVALID_TAG"},
                {"sourceReference", "URL_INVALID"}}) {
            assertThat(reply.hasFieldError(e[0], e[1])).as(e[0]).isTrue();
        }
        var body = requirement(project);
        body.put("acceptanceCriteria", List.of());
        assertThat(lead.post("/api/v1/requirements", body).hasFieldError("acceptanceCriteria", "REQUIRED")).isTrue();
        body.put("acceptanceCriteria", Collections.nCopies(31, Map.of("description", "Valid text")));
        assertThat(lead.post("/api/v1/requirements", body).hasFieldError("acceptanceCriteria", "TOO_MANY")).isTrue();
        body.put("acceptanceCriteria", Collections.nCopies(30, Map.of("description", "é".repeat(1000))));
        body.put("title", "é".repeat(120));
        body.put("description", "é".repeat(8000));
        created(lead.post("/api/v1/requirements", body));
        body.put("description", "é".repeat(8001));
        assertThat(lead.post("/api/v1/requirements", body).hasFieldError("description", "TOO_LONG")).isTrue();
        body.put("description", "Text with a zero byte \u0000 inside it");
        assertThat(lead.post("/api/v1/requirements", body).hasFieldError("description", "INVALID_CHARACTERS")).isTrue();
    }

    @Test
    void requirementNumbersAreUniqueWhenCreatedTogether() {
        String project = created(lead.post("/api/v1/projects", project("SHOP", "Shop")));
        var keys = IntStream.range(0, 12).mapToObj(i -> CompletableFuture.supplyAsync(
                () -> lead.post("/api/v1/requirements", requirement(project)).at("/displayKey"))).map(CompletableFuture::join).toList();
        assertThat(keys).doesNotHaveDuplicates().contains("SHOP-REQ-001", "SHOP-REQ-012");
        var ids = new ArrayList<String>();
        for (int page = 0; page < 3; page++) {
            lead.get("/api/v1/requirements?size=5&sort=title&page=" + page).body().path("items").forEach(i -> ids.add(i.path("id").asString()));
        }
        assertThat(lead.get("/api/v1/projects/" + project).at("/requirementCount")).isEqualTo("12");
        assertThat(ids).hasSize(12).doesNotHaveDuplicates();
    }

    @Test
    void searchTreatsWildcardsAsTextAndFiltersCombine() {
        created(lead.post("/api/v1/projects", project("SHOP", "100% Shop")));
        created(lead.post("/api/v1/projects", project("OTHER", "Other' OR '1'='1")));
        assertThat(lead.get("/api/v1/projects?q=%25").at("/totalItems")).isEqualTo("1");
        assertThat(lead.get("/api/v1/projects?q=_").at("/totalItems")).isEqualTo("0");
        assertThat(lead.get("/api/v1/projects?q='%20OR%20'1'='1").at("/totalItems")).isEqualTo("1");
        assertThat(lead.get("/api/v1/projects?status=ACTIVE&environment=QA&q=shop").at("/totalItems")).isEqualTo("2");
        assertThat(lead.get("/api/v1/projects?environment=STAGING").at("/totalItems")).isEqualTo("0");
        String project = lead.get("/api/v1/projects?q=100").at("/items/0/id");
        created(lead.post("/api/v1/requirements", requirement(project)));
        String today = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString();
        assertThat(lead.get("/api/v1/requirements?priority=HIGH&status=DRAFT&q=req-001&updatedFrom=" + today
                + "&updatedTo=" + today).at("/totalItems")).isEqualTo("1");
        assertThat(lead.get("/api/v1/requirements?updatedFrom=2999-01-01").at("/totalItems")).isEqualTo("0");
    }

    @Test
    void badRequestsGetSafeStandardErrors() {
        for (String path : List.of("/projects/not-a-uuid", "/projects?size=101", "/projects?size=0", "/projects?page=-1",
                "/projects?sort=passwordHash", "/projects?status=NOPE", "/requirements?updatedFrom=yesterday")) {
            var reply = lead.get("/api/v1" + path);
            assertThat(reply.status()).as(path).isEqualTo(400);
            assertThat(reply.at("/correlationId")).hasSize(36);
        }
        for (String body : List.of("{", "[]", "{\"name\": {}}", "{\"workspaceId\": \"" + other + "\"}")) {
            var reply = lead.post("/api/v1/projects", body);
            assertThat(reply.status()).as(body).isEqualTo(400);
            assertThat(reply.raw().body()).doesNotContainIgnoringCase("exception").doesNotContain("com.releaseguard");
        }
        assertThat(lead.get("/api/v1/no-such-page").status()).isEqualTo(404);
        assertThat(lead.get("/actuator/prometheus").status()).isEqualTo(403);
    }

    @Test
    void contractCheckNoticesWrongResponses() {
        assertThat(OpenApi.violations("GET", "/api/v1/auth/me", 200, "{}")).isNotEmpty();
        assertThat(OpenApi.violations("GET", "/api/v1/projects/" + UUID.randomUUID(), 200, "{\"id\":1}")).isNotEmpty();
        assertThat(OpenApi.violations("GET", "/api/v1/projects", 400, "{}")).isNotEmpty();
        assertThat(OpenApi.violations("GET", "/api/v1/projects", 202, "{}")).isNotEmpty();
    }

    @Test
    void revisionsCannotBeRewrittenEvenWithDirectSql() {
        String project = created(lead.post("/api/v1/projects", project("SHOP", "Shop")));
        created(lead.post("/api/v1/requirements", requirement(project)));
        for (String table : List.of("environment_versions", "requirement_versions", "acceptance_criteria")) {
            assertThatThrownBy(() -> jdbc.update("UPDATE " + table + " SET id = id")).as(table)
                    .hasMessageContaining(table + " rows are permanent");
            assertThatThrownBy(() -> jdbc.update("DELETE FROM " + table)).as(table)
                    .hasMessageContaining(table + " rows are permanent");
        }
    }
}
