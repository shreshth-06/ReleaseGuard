package com.releaseguard.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

@ExtendWith(OutputCaptureExtension.class)
class AccountsIT extends IntegrationTest {

    @Value("${local.server.port}")
    int port;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    StringRedisTemplate redis;
    Client admin;
    String members;

    @BeforeEach
    void signIn() {
        redis.delete(redis.keys("login:*"));
        admin = new Client(port);
        var me = admin.login(ADMIN, ADMIN_PASSWORD);
        assertThat(me.status()).isEqualTo(200);
        members = "/api/v1/workspaces/" + me.at("/workspace/id") + "/members";
    }

    private String email() {
        return "person-" + UUID.randomUUID() + "@releaseguard.example";
    }

    private Client.Reply add(String email, String role) {
        return admin.post(members, Map.of("email", email, "displayName", "Test Person", "role", role));
    }

    @Test
    void protectedPagesNeedASession() {
        Client stranger = new Client(port);
        for (String path : List.of("/auth/me", "/projects", "/requirements", "/workspaces", "/audit-events",
                "/settings/workspace", "/projects/" + UUID.randomUUID(), "/no-such-page")) {
            var reply = stranger.get("/api/v1" + path);
            assertThat(reply.status()).as(path).isEqualTo(401);
            assertThat(reply.code()).isEqualTo("UNAUTHORIZED");
        }
    }

    @Test
    void sessionCookieIsHiddenFromScriptsAndOtherSites() {
        Client client = new Client(port);
        var reply = client.login("  " + ADMIN.toUpperCase() + " ", ADMIN_PASSWORD);
        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.raw().headers().allValues("Set-Cookie")).filteredOn(c -> c.startsWith("RG_SESSION="))
                .last().asString().contains("HttpOnly").containsIgnoringCase("SameSite=strict");
        assertThat(reply.raw().body()).doesNotContainIgnoringCase("hash").doesNotContain(ADMIN_PASSWORD);
    }

    @Test
    void wrongPasswordAndUnknownEmailLookTheSame(CapturedOutput output) {
        var wrong = new Client(port).login(ADMIN, "wrong-password-1");
        var unknown = new Client(port).login(email(), "wrong-password-1");
        assertThat(wrong.status()).isEqualTo(401).isEqualTo(unknown.status());
        assertThat(wrong.code()).isEqualTo("INVALID_CREDENTIALS").isEqualTo(unknown.code());
        assertThat(wrong.at("/message")).isEqualTo(unknown.at("/message"));
        assertThat(output.getAll()).doesNotContain("wrong-password-1").doesNotContain(ADMIN_PASSWORD);
    }

    @Test
    void emptyFieldsAreNamed() {
        var reply = new Client(port).login(" ", "");
        assertThat(reply.status()).isEqualTo(400);
        assertThat(reply.hasFieldError("email", "REQUIRED")).isTrue();
        assertThat(reply.hasFieldError("password", "REQUIRED")).isTrue();
    }

    @Test
    void parallelGuessesCannotPassTheLimit() {
        String target = email();
        var statuses = IntStream.range(0, 20).mapToObj(i -> CompletableFuture.supplyAsync(
                () -> new Client(port).login(target, "guess-number-" + i).status())).map(CompletableFuture::join).toList();
        assertThat(statuses).filteredOn(s -> s == 401).hasSize(5);
        assertThat(statuses).filteredOn(s -> s == 429).hasSize(15);
        assertThat(new Client(port).login(ADMIN, ADMIN_PASSWORD).status()).isEqualTo(200);
    }

    @Test
    void changesNeedTheCsrfToken() {
        admin.sendCsrf = false;
        var reply = add(email(), "VIEWER");
        assertThat(reply.status()).isEqualTo(403);
        assertThat(reply.code()).isEqualTo("CSRF_TOKEN_INVALID");
        Client stranger = new Client(port);
        stranger.sendCsrf = false;
        assertThat(stranger.login(ADMIN, ADMIN_PASSWORD).status()).isGreaterThanOrEqualTo(400);
    }

    @Test
    void signInReplacesTheSessionAndSignOutEndsIt() {
        String first = admin.cookie("RG_SESSION");
        admin.login(ADMIN, ADMIN_PASSWORD);
        String second = admin.cookie("RG_SESSION");
        assertThat(second).isNotEqualTo(first);
        assertThat(withSession(first).get("/api/v1/auth/me").status()).isEqualTo(401);
        assertThat(withSession(second).get("/api/v1/auth/me").status()).isEqualTo(200);
        assertThat(admin.post("/api/v1/auth/logout", null).status()).isEqualTo(204);
        assertThat(withSession(second).get("/api/v1/auth/me").status()).isEqualTo(401);
    }

    @Test
    void parallelRequestsKeepOneSessionAndOneCsrfToken() {
        String session = admin.cookie("RG_SESSION");
        String csrf = admin.cookie("XSRF-TOKEN");
        var replies = IntStream.range(0, 16).mapToObj(i -> CompletableFuture.supplyAsync(() -> i % 2 == 0
                ? admin.get("/api/v1/auth/me") : add(email(), "VIEWER"))).map(CompletableFuture::join).toList();
        assertThat(replies).allMatch(r -> r.status() < 300 && r.raw().headers().allValues("Set-Cookie").isEmpty());
        assertThat(admin.cookie("RG_SESSION")).isEqualTo(session);
        assertThat(admin.cookie("XSRF-TOKEN")).isEqualTo(csrf);
    }

    private Client withSession(String id) {
        Client copy = new Client(port);
        var cookie = new java.net.HttpCookie("RG_SESSION", id);
        cookie.setPath("/");
        cookie.setVersion(0);
        copy.cookies.getCookieStore().add(java.net.URI.create("http://localhost:" + port), cookie);
        return copy;
    }

    @Test
    void temporaryPasswordMustBeReplacedFirst(CapturedOutput output) {
        String email = email();
        var added = add(email, "QA_ENGINEER");
        assertThat(added.status()).isEqualTo(201);
        String temporary = added.at("/temporaryPassword");
        assertThat(temporary).hasSize(20);
        assertThat(admin.get(members).raw().body()).contains(email).doesNotContain(temporary);

        Client person = new Client(port);
        var me = person.login(email, temporary);
        assertThat(me.body().path("mustChangePassword").asBoolean()).isTrue();
        assertThat(me.body().path("workspace").isNull()).isTrue();
        assertThat(person.get("/api/v1/projects").code()).isEqualTo("PASSWORD_CHANGE_REQUIRED");

        assertThat(change(person, "not-the-password", "a-new-password-1").hasFieldError("currentPassword", "INCORRECT")).isTrue();
        assertThat(change(person, temporary, "short").hasFieldError("newPassword", "TOO_SHORT")).isTrue();
        assertThat(change(person, temporary, temporary).hasFieldError("newPassword", "UNCHANGED")).isTrue();
        Client elsewhere = new Client(port);
        elsewhere.login(email, temporary);
        assertThat(change(person, temporary, "a-new-password-1").status()).isEqualTo(200);
        assertThat(person.get("/api/v1/projects").status()).isEqualTo(200);
        assertThat(elsewhere.get("/api/v1/auth/me").status()).isEqualTo(401);
        assertThat(new Client(port).login(email, temporary).status()).isEqualTo(401);
        assertThat(output.getAll()).doesNotContain(temporary).doesNotContain("a-new-password-1");
        assertThat(jdbc.queryForObject("SELECT password_hash FROM users WHERE email = ?", String.class, email))
                .startsWith("$argon2id$");
        assertThat(jdbc.queryForObject("SELECT string_agg(coalesce(before_value::text, '') || coalesce(after_value::text, ''), '') "
                + "FROM audit_events", String.class)).doesNotContain(temporary).doesNotContain("argon2");
    }

    private Client.Reply change(Client client, String current, String replacement) {
        return client.post("/api/v1/auth/password", Map.of("currentPassword", current, "newPassword", replacement));
    }

    private Client member(String role, Map<String, String> ids) {
        String email = email();
        var added = add(email, role);
        ids.put("id", added.at("/id"));
        Client person = new Client(port);
        person.login(email, added.at("/temporaryPassword"));
        change(person, added.at("/temporaryPassword"), "a-new-password-1");
        ids.put("email", email);
        return person;
    }

    @Test
    void roleChangesAndRemovalWorkAtOnce() {
        Map<String, String> ids = new HashMap<>();
        Client lead = member("QA_LEAD", ids);
        assertThat(lead.get(members).status()).isEqualTo(200);
        admin.patch(members + "/" + ids.get("id"), Map.of("role", "VIEWER"));
        assertThat(lead.get(members).status()).isEqualTo(403);
        assertThat(admin.patch(members + "/" + ids.get("id"), Map.of("status", "REVOKED")).status()).isEqualTo(200);
        assertThat(lead.get("/api/v1/auth/me").status()).isEqualTo(401);
        assertThat(new Client(port).login(ids.get("email"), "a-new-password-1").code()).isEqualTo("INVALID_CREDENTIALS");
    }

    @Test
    void passwordResetEndsSessions() {
        Map<String, String> ids = new HashMap<>();
        Client person = member("DEVELOPER", ids);
        var reset = admin.patch(members + "/" + ids.get("id"), Map.of("resetPassword", true));
        assertThat(reset.at("/temporaryPassword")).hasSize(20);
        assertThat(person.get("/api/v1/auth/me").status()).isEqualTo(401);
        assertThat(new Client(port).login(ids.get("email"), reset.at("/temporaryPassword")).status()).isEqualTo(200);
    }

    @Test
    void onlyAdministratorsManagePeopleAndSettings() {
        Map<String, Object> invitation = Map.of("email", email(), "displayName", "X", "role", "ADMIN");
        for (String role : List.of("QA_LEAD", "QA_ENGINEER", "DEVELOPER", "VIEWER")) {
            Map<String, String> ids = new HashMap<>();
            Client person = member(role, ids);
            assertThat(person.post(members, invitation).status()).as(role).isEqualTo(403);
            assertThat(person.patch(members + "/" + ids.get("id"), Map.of("role", "ADMIN")).status()).isEqualTo(403);
            assertThat(person.patch("/api/v1/settings/workspace", Map.of("name", "Taken over")).status()).isEqualTo(403);
            assertThat(person.get(members).status()).isEqualTo(role.equals("QA_LEAD") ? 200 : 403);
            assertThat(person.get("/api/v1/audit-events").status()).isEqualTo(role.equals("VIEWER") ? 403 : 200);
        }
    }

    @Test
    void developersDoNotSeeMemberEvents() {
        Client developer = member("DEVELOPER", new HashMap<>());
        assertThat(admin.get("/api/v1/audit-events?size=100").raw().body()).contains("MEMBER_ADDED");
        assertThat(developer.get("/api/v1/audit-events?size=100").raw().body()).doesNotContain("MEMBER");
    }

    @Test
    void aWorkspaceKeepsAnAdministrator() {
        String own = admin.get(members).body().valueStream().filter(m -> m.path("email").asString().equals(ADMIN))
                .findFirst().orElseThrow().path("id").asString();
        assertThat(admin.patch(members + "/" + own, Map.of("role", "VIEWER")).code()).isEqualTo("LAST_ADMIN");
        assertThat(admin.patch(members + "/" + own, Map.of("status", "REVOKED")).code()).isEqualTo("LAST_ADMIN");
    }

    @Test
    void duplicateAndInvalidMembersAreRefused() {
        String email = email();
        add(email, "VIEWER");
        var again = add(email.toUpperCase(), "VIEWER");
        assertThat(again.status()).isEqualTo(409);
        assertThat(again.hasFieldError("email", "DUPLICATE")).isTrue();
        var invalid = admin.post(members, Map.of("email", "nobody", "displayName", " ", "role", "OWNER"));
        assertThat(invalid.hasFieldError("email", "INVALID_EMAIL")).isTrue();
        assertThat(invalid.hasFieldError("displayName", "REQUIRED")).isTrue();
        assertThat(invalid.hasFieldError("role", "INVALID_VALUE")).isTrue();
    }

    @Test
    void workspaceSettingsAreValidatedAndVersioned() {
        var now = admin.get("/api/v1/settings/workspace").body();
        Map<String, Object> change = new HashMap<>(Map.of("name", "  Quality team ", "timezone", "Asia/Kolkata",
                "runTimeoutMinutes", 20, "stepTimeoutSeconds", 10, "version", now.path("version").asLong()));
        assertThat(admin.patch("/api/v1/settings/workspace", change).at("/name")).isEqualTo("Quality team");
        change.put("name", "Other name");
        assertThat(admin.patch("/api/v1/settings/workspace", change).code()).isEqualTo("STALE_UPDATE");
        change.putAll(Map.of("name", "ab", "timezone", "Mars/Base", "runTimeoutMinutes", 31, "stepTimeoutSeconds", 0));
        assertThat(admin.patch("/api/v1/settings/workspace", change).body().path("fieldErrors").size()).isEqualTo(4);
    }

    @Test
    void aRedisOutageGivesAStandardErrorAndKeepsTheSession() {
        String id = REDIS.getContainerId();
        REDIS.getDockerClient().pauseContainerCmd(id).exec();
        try {
            var reply = admin.get("/api/v1/auth/me");
            assertThat(reply.status()).isEqualTo(503);
            assertThat(reply.code()).isEqualTo("DEPENDENCY_UNAVAILABLE");
            assertThat(reply.raw().body()).doesNotContainIgnoringCase("redis");
        } finally {
            REDIS.getDockerClient().unpauseContainerCmd(id).exec();
        }
        assertThat(admin.get("/api/v1/auth/me").status()).isEqualTo(200);
    }
}
