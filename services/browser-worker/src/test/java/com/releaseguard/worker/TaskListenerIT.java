package com.releaseguard.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.releaseguard.worker.messaging.CoreSigner;
import com.releaseguard.worker.messaging.EventContracts;
import com.releaseguard.worker.messaging.Topics;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local")
class TaskListenerIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SENT = "2026-12-19T12:00:00Z";

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0")
            .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        String request = Topics.WORKER_TASK_REQUESTED;
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(request, Topics.dlqFor(request), Topics.WORKER_TASK_COMPLETED).stream()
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

    private JsonNode answer(String file, String... changes) throws Exception {
        String taskId = UUID.randomUUID().toString();
        String event = Files.readString(Path.of(System.getProperty("contracts.dir"),
                "fixtures/events/rg.worker.task.requested.v1/valid/" + file));
        event = event.replace(JSON.readTree(event).at("/payload/taskId").asString(), taskId);
        for (int i = 0; i < changes.length; i += 2) {
            assertThat(event).contains(changes[i]);
            event = event.replace(changes[i], changes[i + 1]);
        }
        event = CoreSigner.sign(event);
        kafka.send(Topics.WORKER_TASK_REQUESTED, taskId, event);
        JsonNode reply = contracts.parse(Topics.WORKER_TASK_COMPLETED, awaitKey(Topics.WORKER_TASK_COMPLETED, taskId).value());
        assertThat(reply.get("correlationId")).isEqualTo(JSON.readTree(event).get("correlationId"));
        assertThat(reply.at("/payload/taskId").asString()).isEqualTo(taskId);
        return reply.get("payload");
    }

    @Test
    void aHealthCheckIsAnswered() throws Exception {
        assertThat(answer("health-check.json", SENT, Instant.now().toString()).get("status").asString()).isEqualTo("SUCCEEDED");
    }

    @Test
    void aTaskThatArrivesAgainIsAnsweredOnce() throws Exception {
        String taskId = UUID.randomUUID().toString();
        String event = Files.readString(Path.of(System.getProperty("contracts.dir"), "fixtures/events/rg.worker.task.requested.v1/valid/health-check.json")).replace(SENT, Instant.now().toString());
        event = CoreSigner.sign(event.replace(JSON.readTree(event).at("/payload/taskId").asString(), taskId));
        kafka.send(Topics.WORKER_TASK_REQUESTED, taskId, event);
        kafka.send(Topics.WORKER_TASK_REQUESTED, taskId, event);
        answer("health-check.json", SENT, Instant.now().toString());
        int answers = 0;
        try (var consumer = new KafkaConsumer<>(Map.<String, Object>of("bootstrap.servers", KAFKA.getBootstrapServers(), "group.id", "test-" + UUID.randomUUID(), "auto.offset.reset", "earliest"),
                new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(Topics.WORKER_TASK_COMPLETED));
            for (int i = 0; i < 12; i++) {
                for (var record : consumer.poll(Duration.ofMillis(300))) {
                    answers += taskId.equals(record.key()) ? 1 : 0;
                }
            }
        }
        assertThat(answers).isEqualTo(1);
    }

    @Test
    void aTargetOutsideTheWorkersOwnListIsRefused() throws Exception {
        for (String file : List.of("example.json", "discovery.json")) {
            var reply = answer(file, SENT, Instant.now().toString());
            assertThat(reply.get("status").asString()).isEqualTo("FAILED");
            assertThat(reply.get("diagnosticCode").asString()).isEqualTo("TARGET_NOT_ALLOWED");
        }
    }

    @Test
    void anOldTaskIsSkipped() throws Exception {
        assertThat(answer("health-check.json").get("diagnosticCode").asString()).isEqualTo("TASK_EXPIRED");
    }

    @Test
    void aMalformedTaskGoesToTheDeadLetterTopic() {
        String key = UUID.randomUUID().toString();
        kafka.send(Topics.WORKER_TASK_REQUESTED, key, "{}");
        assertThat(header(awaitKey(Topics.dlqFor(Topics.WORKER_TASK_REQUESTED), key), "rg-error-code")).isEqualTo("CONTRACT_VIOLATION");
    }

    @Test
    void aTaskThatCoreDidNotSignIsRefused() throws Exception {
        String key = UUID.randomUUID().toString();
        kafka.send(Topics.WORKER_TASK_REQUESTED, key, Files.readString(Path.of(System.getProperty("contracts.dir"),
                "fixtures/events/rg.worker.task.requested.v1/valid/health-check.json")).replace(SENT, Instant.now().toString()));
        assertThat(header(awaitKey(Topics.dlqFor(Topics.WORKER_TASK_REQUESTED), key), "rg-error-code")).isEqualTo("SIGNATURE_INVALID");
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
