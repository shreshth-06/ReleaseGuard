package com.releaseguard.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

class SessionsIT extends IntegrationTest {

    private static final String ME = "/api/v1/auth/me";
    @Value("${local.server.port}")
    int port;
    @Autowired
    StringRedisTemplate redis;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    TransactionTemplate transaction;
    @Autowired
    TestClock clock;
    Client person;

    @BeforeEach
    void signIn() {
        redis.delete(redis.keys("login:*"));
        person = new Client(port);
        assertThat(person.login(ADMIN, ADMIN_PASSWORD).status()).isEqualTo(200);
    }

    @AfterEach
    void presentTime() {
        clock.reset();
    }

    private Client with(String session) {
        Client client = new Client(port);
        try {
            client.cookies.put(URI.create("http://localhost:" + port + "/"),
                    Map.of("Set-Cookie", List.of("RG_SESSION=" + session + "; Path=/; HttpOnly")));
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        return client;
    }

    private static boolean setsSession(Client.Reply reply) {
        return reply.raw().headers().allValues("Set-Cookie").stream().anyMatch(c -> c.startsWith("RG_SESSION="));
    }

    private static String answer(java.net.Socket socket) throws Exception {
        var text = new StringBuilder();
        var in = socket.getInputStream();
        while (!text.toString().contains("correlationId")) {
            int next = in.read();
            if (next < 0) {
                break;
            }
            text.append((char) next);
        }
        return text.toString();
    }

    @Test
    void aLargeRequestIsRefusedBeforeAnythingReadsIt() throws Exception {
        try (var socket = new java.net.Socket("localhost", port)) {
            socket.setSoTimeout(5000);
            socket.getOutputStream().write("POST /api/v1/auth/login HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/json\r\nContent-Length: 62914560\r\n\r\n".getBytes());
            assertThat(answer(socket)).startsWith("HTTP/1.1 413").contains("REQUEST_TOO_LARGE");
        }
        try (var socket = new java.net.Socket("localhost", port)) {
            socket.setSoTimeout(5000);
            socket.getOutputStream().write("POST /api/v1/auth/login HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/json\r\nTransfer-Encoding: chunked\r\n\r\n".getBytes());
            assertThat(answer(socket)).startsWith("HTTP/1.1 411").contains("LENGTH_REQUIRED");
        }
    }

    @Test
    void endsAfterThirtyIdleMinutesAndNotBefore() {
        clock.advance(Duration.ofMinutes(29));
        assertThat(person.get(ME).status()).isEqualTo(200);
        clock.advance(Duration.ofMinutes(29));
        assertThat(person.get(ME).status()).isEqualTo(200);
        String id = person.cookie("RG_SESSION");
        clock.advance(Duration.ofMinutes(30));
        assertThat(person.get("/api/v1/projects").code()).isEqualTo("UNAUTHORIZED");
        clock.reset();
        assertThat(with(id).get(ME).status()).isEqualTo(401);
    }

    @Test
    void endsAfterTwelveHoursEvenInConstantUse() {
        for (int i = 0; i < 35; i++) {
            clock.advance(Duration.ofMinutes(20));
            assertThat(person.get(ME).status()).as("after %d minutes", (i + 1) * 20).isEqualTo(200);
        }
        clock.advance(Duration.ofMinutes(19));
        assertThat(person.get(ME).status()).isEqualTo(200);
        clock.advance(Duration.ofMinutes(1));
        assertThat(person.get(ME).status()).isEqualTo(401);
    }

    @Test
    void anExpiredSessionCannotChangeAnything() {
        long projects = jdbc.queryForObject("SELECT count(*) FROM projects", Long.class);
        clock.advance(Duration.ofMinutes(31));
        var reply = person.post("/api/v1/projects", Map.of("projectKey", "LATE", "name", "Too late",
                "initialEnvironment", Map.of("name", "QA", "baseUrl", "http://buggyshop:3001", "allowedRoutePrefixes", List.of("/"))));
        assertThat(reply.status()).isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM projects", Long.class)).isEqualTo(projects);
        assertThat(person.login(ADMIN, ADMIN_PASSWORD).status()).isEqualTo(200);
    }

    @Test
    void redisRemovesIdleSessionsByItself() {
        redis.delete(redis.keys("spring:session:*"));
        person.login(ADMIN, ADMIN_PASSWORD);
        assertThat(redis.keys("spring:session:*")).hasSize(1)
                .allSatisfy(key -> assertThat(redis.getExpire(key)).isBetween(1700L, 1800L));
    }

    @Test
    void aPlantedSessionIdIsNeverUsed() {
        Client victim = with("cGxhbnRlZC1ieS1hbi1hdHRhY2tlcg==");
        victim.login(ADMIN, ADMIN_PASSWORD);
        assertThat(victim.cookie("RG_SESSION")).isNotEqualTo("cGxhbnRlZC1ieS1hbi1hdHRhY2tlcg==");
        assertThat(with("cGxhbnRlZC1ieS1hbi1hdHRhY2tlcg==").get(ME).status()).isEqualTo(401);
        String attackers = person.cookie("RG_SESSION");
        Client second = with(attackers);
        second.login(ADMIN, ADMIN_PASSWORD);
        assertThat(second.cookie("RG_SESSION")).isNotEqualTo(attackers);
        assertThat(with(attackers).get(ME).status()).isEqualTo(401);
    }

    @Test
    void visitorsWithoutAnAccountGetNoSession() {
        Client stranger = new Client(port);
        assertThat(setsSession(stranger.get(ME))).isFalse();
        assertThat(setsSession(stranger.login(ADMIN, "wrong-password"))).isFalse();
    }

    @Test
    void aLateRequestWithTheOldSessionDoesNotDisturbTheNewOne() {
        Client old = with(person.cookie("RG_SESSION"));
        person.login(ADMIN, ADMIN_PASSWORD);
        var late = old.get(ME);
        assertThat(late.status()).isEqualTo(401);
        assertThat(setsSession(late)).isFalse();
        assertThat(person.get(ME).status()).isEqualTo(200);
    }

    @Test
    void parallelSignInsOfOnePersonAreSeparateSessions() {
        var clients = IntStream.range(0, 4).mapToObj(i -> new Client(port)).toList();
        clients.stream().map(c -> CompletableFuture.runAsync(() -> c.login(ADMIN, ADMIN_PASSWORD))).toList()
                .forEach(CompletableFuture::join);
        assertThat(clients).extracting(c -> c.cookie("RG_SESSION")).doesNotHaveDuplicates().doesNotContainNull();
        clients.getFirst().post("/api/v1/auth/logout", null);
        assertThat(clients).extracting(c -> c.get(ME).status()).containsExactly(401, 200, 200, 200);
    }

    @Test
    void signingOutWinsOverRequestsStillRunning() throws Exception {
        String id = person.cookie("RG_SESSION");
        var running = new ArrayList<CompletableFuture<Client.Reply>>();
        transaction.executeWithoutResult(t -> {
            jdbc.execute("LOCK TABLE projects IN ACCESS EXCLUSIVE MODE");
            for (int i = 0; i < 5; i++) {
                running.add(CompletableFuture.supplyAsync(() -> with(id).get("/api/v1/projects")));
            }
            pause();
            assertThat(person.post("/api/v1/auth/logout", null).status()).isEqualTo(204);
        });
        var replies = running.stream().map(CompletableFuture::join).toList();
        assertThat(replies).allSatisfy(r -> {
            assertThat(r.status()).isEqualTo(401);
            assertThat(setsSession(r)).isFalse();
        });
        assertThat(with(id).get(ME).status()).isEqualTo(401);
    }

    private static void pause() {
        try {
            Thread.sleep(700);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void signingOutDuringABurstNeverLeavesAUsableSession() {
        for (int round = 0; round < 10; round++) {
            person.login(ADMIN, ADMIN_PASSWORD);
            String id = person.cookie("RG_SESSION");
            var burst = IntStream.range(0, 12).mapToObj(i -> CompletableFuture.supplyAsync(() -> with(id).get(ME).status())).toList();
            person.post("/api/v1/auth/logout", null);
            assertThat(burst.stream().map(CompletableFuture::join)).allMatch(s -> s == 200 || s == 401);
            assertThat(with(id).get(ME).status()).isEqualTo(401);
        }
    }

    @Test
    void remainsOfADeletedSessionAreNotASession() {
        redis.delete(redis.keys("spring:session:*"));
        person.login(ADMIN, ADMIN_PASSWORD);
        String id = person.cookie("RG_SESSION");
        String key = redis.keys("spring:session:*").iterator().next();
        redis.opsForHash().delete(key, "creationTime", "maxInactiveInterval", "sessionAttr:userId");
        assertThat(with(id).get(ME).status()).isEqualTo(401);
        assertThat(redis.hasKey(key)).isFalse();
    }

    @Test
    void sessionsFromBeforeTheTimeFieldsExistedHaveEnded() {
        redis.delete(redis.keys("spring:session:*"));
        person.login(ADMIN, ADMIN_PASSWORD);
        redis.opsForHash().delete(redis.keys("spring:session:*").iterator().next(), "sessionAttr:startedAt", "sessionAttr:lastSeenAt");
        assertThat(person.get(ME).status()).isEqualTo(401);
    }
}
