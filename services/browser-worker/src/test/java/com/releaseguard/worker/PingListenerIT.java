package com.releaseguard.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.releaseguard.worker.messaging.CoreSigner;
import com.releaseguard.worker.messaging.EventContracts;
import com.releaseguard.worker.messaging.Topics;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local")
class PingListenerIT {

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0")
            .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        String request = Topics.DIAGNOSTIC_PING_REQUESTED;
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(request, Topics.dlqFor(request), Topics.DIAGNOSTIC_PING_COMPLETED).stream()
                    .map(name -> new NewTopic(name, 1, (short) 1)).toList()).all().get();
        }
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        String publicKey = CoreSigner.publicKeyFile();
        registry.add("releaseguard.signing-public-key-file", () -> publicKey);
    }

    @Autowired
    KafkaTemplate<String, String> kafka;
    @Autowired
    EventContracts contracts;

    @Test
    void repliesWithTheSameCorrelationId() throws Exception {
        UUID correlation = UUID.randomUUID();
        String pingId = UUID.randomUUID().toString();
        String event = Files.readString(Path.of(System.getProperty("contracts.dir"),
                "fixtures/events/rg.diagnostic.ping.requested.v1/valid/example.json"))
                .replace("00000000-0000-4000-8000-000000000002", correlation.toString())
                .replace("00000000-0000-4000-8000-000000000016", pingId);
        kafka.send(Topics.DIAGNOSTIC_PING_REQUESTED, pingId, event);
        var reply = contracts.parse(Topics.DIAGNOSTIC_PING_COMPLETED,
                awaitKey(Topics.DIAGNOSTIC_PING_COMPLETED, pingId).value());
        assertThat(reply.get("correlationId").asString()).isEqualTo(correlation.toString());
    }

    @Test
    void malformedMessagesGoToTheDeadLetterTopicUnchanged() {
        String key = UUID.randomUUID().toString();
        String correlation = UUID.randomUUID().toString();
        String body = "{\"correlationId\":\"" + correlation + "\"}";
        kafka.send(Topics.DIAGNOSTIC_PING_REQUESTED, key, body);
        var dead = awaitKey("rg.dlq.diagnostic.ping.requested.v1", key);
        assertThat(dead.value()).isEqualTo(body);
        assertThat(header(dead, "rg-source-topic")).isEqualTo(Topics.DIAGNOSTIC_PING_REQUESTED);
        assertThat(header(dead, "rg-consumer-group")).isEqualTo("rg.browser-worker.diagnostics");
        assertThat(header(dead, "rg-error-code")).isEqualTo("CONTRACT_VIOLATION");
        assertThat(header(dead, "rg-correlation-id")).isEqualTo(correlation);
        assertThat(header(dead, "rg-source-partition")).isEqualTo("0");
        assertThat(Long.parseLong(header(dead, "rg-source-offset"))).isNotNegative();
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        return new String(record.headers().lastHeader(name).value(), java.nio.charset.StandardCharsets.UTF_8);
    }

    private static ConsumerRecord<String, String> awaitKey(String topic, String key) {
        Map<String, Object> config = Map.of("bootstrap.servers", KAFKA.getBootstrapServers(),
                "group.id", "test-" + UUID.randomUUID(), "auto.offset.reset", "earliest");
        try (var consumer = new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(topic));
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (System.nanoTime() < deadline) {
                for (var record : consumer.poll(Duration.ofMillis(300))) {
                    if (key.equals(record.key())) {
                        return record;
                    }
                }
            }
        }
        throw new AssertionError("No record with the expected key on " + topic);
    }
}
