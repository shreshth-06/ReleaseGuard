package com.releaseguard.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;

class SignInLimitsIT extends IntegrationTest {

    @Value("${local.server.port}")
    int port;
    @Autowired
    StringRedisTemplate redis;

    @BeforeEach
    void start() {
        redis.delete(redis.keys("login:*"));
    }

    private int signIn(String source, String email, String password) {
        Client client = new Client(port);
        client.source = source;
        return client.login(email, password).status();
    }

    private List<Integer> together(int count, java.util.function.IntUnaryOperator attempt) {
        return IntStream.range(0, count).mapToObj(i -> CompletableFuture.supplyAsync(() -> attempt.applyAsInt(i)))
                .toList().stream().map(CompletableFuture::join).toList();
    }

    @Test
    void oneAccountFromOneAddressGetsFiveTriesAndNobodyElseIsAffected() {
        assertThat(together(20, i -> signIn("203.0.113.1", ADMIN, "wrong-" + i))).filteredOn(s -> s == 401).hasSize(5);
        assertThat(signIn("203.0.113.1", ADMIN, ADMIN_PASSWORD)).isEqualTo(429);
        assertThat(signIn("203.0.113.1", "someone-else@releaseguard.example", "wrong")).isEqualTo(401);
        assertThat(signIn("203.0.113.2", ADMIN, ADMIN_PASSWORD)).isEqualTo(200);
    }

    @Test
    void oneAddressGetsAHundredTriesOverAllAccounts() {
        var statuses = together(120, i -> signIn("203.0.113.1", UUID.randomUUID() + "@releaseguard.example", "wrong"));
        assertThat(statuses).filteredOn(s -> s == 401).hasSize(100);
        assertThat(signIn("203.0.113.1", ADMIN, ADMIN_PASSWORD)).isEqualTo(429);
        assertThat(signIn("203.0.113.2", ADMIN, ADMIN_PASSWORD)).isEqualTo(200);
    }

    @Test
    void oneAccountFromManyAddressesGetsFiftyTriesAndOtherAccountsStillWork() {
        String target = UUID.randomUUID() + "@releaseguard.example";
        var statuses = together(80, i -> signIn("198.51.100." + i, target, "wrong"));
        assertThat(statuses).filteredOn(s -> s == 401).hasSize(50);
        assertThat(signIn("203.0.113.2", ADMIN, ADMIN_PASSWORD)).isEqualTo(200);
    }

    @Test
    void refusedAndSuccessfulAttemptsDoNotUseUpTheSharedLimit() {
        for (int i = 0; i < 30; i++) {
            signIn("203.0.113.1", ADMIN, "wrong");
        }
        assertThat(redis.opsForValue().get("login:source:203.0.113.1")).isEqualTo("5");
        for (int i = 0; i < 8; i++) {
            assertThat(signIn("203.0.113.3", ADMIN, ADMIN_PASSWORD)).isEqualTo(200);
        }
        assertThat(redis.opsForValue().get("login:source:203.0.113.3")).isEqualTo("0");
    }

    @Test
    void theBlockEndsWithItsWindow() {
        for (int i = 0; i < 6; i++) {
            signIn("203.0.113.1", ADMIN, "wrong");
        }
        for (String key : redis.keys("login:*")) {
            assertThat(redis.getExpire(key)).as(key).isBetween(800L, 900L);
            assertThat(key).doesNotContain("@");
            redis.expire(key, Duration.ofMillis(1));
        }
        pause();
        assertThat(redis.keys("login:*")).isEmpty();
        assertThat(signIn("203.0.113.1", ADMIN, ADMIN_PASSWORD)).isEqualTo(200);
    }

    private static void pause() {
        try {
            Thread.sleep(100);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
