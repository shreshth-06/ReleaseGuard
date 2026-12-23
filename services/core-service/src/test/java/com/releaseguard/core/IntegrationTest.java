package com.releaseguard.core;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local")
@Import(IntegrationTest.Time.class)
public abstract class IntegrationTest {

    static final String ADMIN = "admin@releaseguard.example";
    static final String ADMIN_PASSWORD = "synthetic-admin-password";

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7");
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8.12.2")
            .withCommand("redis-server", "--requirepass", "test-only").withExposedPorts(6379);

    @TestConfiguration
    static class Time {
        @Bean
        @Primary
        TestClock testClock() {
            return new TestClock();
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Startables.deepStart(POSTGRES, KAFKA, REDIS).join();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> "test-only");
        registry.add("server.servlet.session.cookie.secure", () -> "false");
        registry.add("releaseguard.allowed-targets", () -> "http://buggyshop:3001, https://shop.example.com");
        registry.add("releaseguard.trusted-proxies", () -> "localhost");
        registry.add("releaseguard.admin.email", () -> ADMIN);
        registry.add("releaseguard.admin.password", () -> ADMIN_PASSWORD);
    }
}
