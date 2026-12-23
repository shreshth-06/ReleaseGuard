package com.releaseguard.worker.runs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.releaseguard.worker.messaging.CoreSigner;
import com.releaseguard.worker.messaging.EventContracts;
import com.releaseguard.worker.messaging.SignatureCheck;
import com.releaseguard.worker.messaging.Topics;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RunListenerIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    @Container
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0").withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");
    private static final String EARLY = UUID.randomUUID().toString();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(Topics.ALL.stream().flatMap(t -> java.util.stream.Stream.of(t, Topics.dlqFor(t))).map(name -> new NewTopic(name, 1, (short) 1)).toList()).all().get();
        }
        try (var producer = new org.apache.kafka.clients.producer.KafkaProducer<>(Map.of("bootstrap.servers", (Object) KAFKA.getBootstrapServers()),
                new org.apache.kafka.common.serialization.StringSerializer(), new org.apache.kafka.common.serialization.StringSerializer())) {
            producer.send(new org.apache.kafka.clients.producer.ProducerRecord<>(Topics.EXECUTION_CANCELLATION_REQUESTED, EARLY, cancellation(EARLY))).get();
            producer.send(new org.apache.kafka.clients.producer.ProducerRecord<>(Topics.EXECUTION_RUN_REQUESTED, EARLY, request(EARLY))).get();
        }
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("releaseguard.signing-public-key-file", () -> {
            try {
                return CoreSigner.publicKeyFile();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    @Autowired
    KafkaTemplate<String, String> kafka;
    @Autowired
    EventContracts contracts;

    private static ObjectNode example(String topic, String execution) throws Exception {
        var event = (ObjectNode) JSON.readTree(Files.readString(Path.of(System.getProperty("contracts.dir"), "fixtures/events/" + topic + "/valid/example.json")));
        ((ObjectNode) event.get("payload")).put("executionId", execution).put("runId", execution);
        return event;
    }

    private static String request(String execution) throws Exception {
        return request(execution, java.time.Instant.now());
    }

    private static String request(String execution, java.time.Instant sent) throws Exception {
        var event = example(Topics.EXECUTION_RUN_REQUESTED, execution);
        event.put("occurredAt", sent.toString());
        event.at("/payload/testCases").forEach(t -> ((ObjectNode) t).put("contentHash", SignatureCheck.hash(t.get("plan"))));
        return CoreSigner.sign(event.toString());
    }

    private static String cancellation(String execution) throws Exception {
        return CoreSigner.sign(example(Topics.EXECUTION_CANCELLATION_REQUESTED, execution).toString());
    }

    private static List<ConsumerRecord<String, String>> all(String topic, String key, int atLeast) {
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        try (var consumer = new KafkaConsumer<>(Map.of("bootstrap.servers", KAFKA.getBootstrapServers(), "group.id", "test-" + UUID.randomUUID(), "auto.offset.reset", "earliest"),
                new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(topic));
            long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (System.nanoTime() < end && found.size() < atLeast) {
                consumer.poll(Duration.ofMillis(300)).forEach(r -> {
                    if (key.equals(r.key())) {
                        found.add(r);
                    }
                });
            }
            consumer.poll(Duration.ofSeconds(1)).forEach(r -> {
                if (key.equals(r.key())) {
                    found.add(r);
                }
            });
        }
        return found;
    }

    private static String refusal(String run, String message, KafkaTemplate<String, String> kafka) {
        return refusal(Topics.EXECUTION_RUN_REQUESTED, run, message, kafka);
    }

    private static String refusal(String topic, String run, String message, KafkaTemplate<String, String> kafka) {
        kafka.send(topic, run, message);
        var dead = all(Topics.dlqFor(topic), run, 1);
        assertThat(dead).hasSize(1);
        return new String(dead.getFirst().headers().lastHeader("rg-error-code").value(), StandardCharsets.UTF_8);
    }

    @Test
    void aSignedRunIsCarriedOutOnceEvenWhenItArrivesTwice() throws Exception {
        String run = UUID.randomUUID().toString();
        String message = request(run);
        kafka.send(Topics.EXECUTION_RUN_REQUESTED, run, message);
        kafka.send(Topics.EXECUTION_RUN_REQUESTED, run, message);
        String after = UUID.randomUUID().toString();
        kafka.send(Topics.EXECUTION_RUN_REQUESTED, after, request(after));
        assertThat(all(Topics.EXECUTION_RUN_COMPLETED, after, 1)).hasSize(1);
        var ends = all(Topics.EXECUTION_RUN_COMPLETED, run, 1);
        assertThat(ends).hasSize(1);
        JsonNode end = contracts.parse(Topics.EXECUTION_RUN_COMPLETED, ends.getFirst().value());
        assertThat(end.at("/payload/status").asString()).isEqualTo("ERROR");
        assertThat(end.at("/payload/errorCode").asString()).isEqualTo("TARGET_NOT_ALLOWED");
        assertThat(end.at("/payload/counts/skipped").asInt()).isEqualTo(JSON.readTree(message).at("/payload/testCases").size());
        assertThat(end.at("/payload/attemptCount").asInt()).isZero();
        var progress = all(Topics.EXECUTION_RUN_PROGRESSED, run, 1);
        assertThat(progress).hasSize(1);
        assertThat(contracts.parse(Topics.EXECUTION_RUN_PROGRESSED, progress.getFirst().value()).at("/payload/kind").asString()).isEqualTo("STARTED");
    }

    @Test
    void aRunThatWaitedForDaysIsNotCarriedOutAndSaysSo() throws Exception {
        String run = UUID.randomUUID().toString();
        kafka.send(Topics.EXECUTION_RUN_REQUESTED, run, request(run, java.time.Instant.now().minus(Duration.ofHours(25))));
        JsonNode end = contracts.parse(Topics.EXECUTION_RUN_COMPLETED, all(Topics.EXECUTION_RUN_COMPLETED, run, 1).getFirst().value());
        assertThat(end.at("/payload/status").asString()).isEqualTo("ERROR");
        assertThat(end.at("/payload/errorCode").asString()).isEqualTo("RUN_EXPIRED");
        assertThat(end.at("/payload/attemptCount").asInt()).isZero();
        String b = UUID.randomUUID().toString();
        String old = java.time.Instant.now().minus(Duration.ofHours(25)).toString();
        assertThat(refusal(b, request(b, java.time.Instant.parse(old)).replace(old, java.time.Instant.now().toString()), kafka)).isEqualTo("SIGNATURE_INVALID");
    }

    @Test
    void forgedOrChangedRunsNeverStart() throws Exception {
        String a = UUID.randomUUID().toString();
        assertThat(refusal(a, example(Topics.EXECUTION_RUN_REQUESTED, a).toString(), kafka)).isEqualTo("SIGNATURE_INVALID");
        String b = UUID.randomUUID().toString();
        assertThat(refusal(b, request(b).replace("\"retryCount\":1", "\"retryCount\":2"), kafka)).isEqualTo("SIGNATURE_INVALID");
        String c = UUID.randomUUID().toString();
        assertThat(refusal(c, CoreSigner.sign(example(Topics.EXECUTION_RUN_REQUESTED, c).toString()), kafka)).isEqualTo("PLAN_CHANGED");
        String d = UUID.randomUUID().toString();
        var unsigned = example(Topics.EXECUTION_RUN_REQUESTED, d);
        ((ObjectNode) unsigned.get("payload")).remove("signature");
        assertThat(refusal(d, unsigned.toString(), kafka)).isEqualTo("CONTRACT_VIOLATION");
        for (String run : List.of(a, b, c, d)) {
            assertThat(all(Topics.EXECUTION_RUN_PROGRESSED, run, 0)).isEmpty();
        }
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            var partition = new TopicPartition(Topics.EXECUTION_RUN_REQUESTED, 0);
            long end = admin.listOffsets(Map.of(partition, OffsetSpec.latest())).partitionResult(partition).get().offset();
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                    assertThat(admin.listConsumerGroupOffsets("rg.browser-worker.execution").partitionsToOffsetAndMetadata().get().get(partition).offset()).isEqualTo(end));
        }
    }

    @Test
    void aForgedCancellationIsRefusedAndTheRunGoesOn() throws Exception {
        String topic = Topics.EXECUTION_CANCELLATION_REQUESTED;
        String a = UUID.randomUUID().toString();
        assertThat(refusal(topic, a, example(topic, a).toString(), kafka)).isEqualTo("SIGNATURE_INVALID");
        String b = UUID.randomUUID().toString();
        String other = UUID.randomUUID().toString();
        assertThat(refusal(topic, b, cancellation(other).replace(other, b), kafka)).isEqualTo("SIGNATURE_INVALID");
        String c = UUID.randomUUID().toString();
        var unsigned = example(topic, c);
        ((ObjectNode) unsigned.get("payload")).remove("signature");
        assertThat(refusal(topic, c, unsigned.toString(), kafka)).isEqualTo("CONTRACT_VIOLATION");
        for (String run : List.of(a, b, c)) {
            kafka.send(Topics.EXECUTION_RUN_REQUESTED, run, request(run));
            assertThat(all(Topics.EXECUTION_RUN_COMPLETED, run, 1)).as("not cancelled").hasSize(1);
        }
    }

    @Test
    void aRunCancelledBeforeTheWorkerStartedIsNotCarriedOut() {
        assertThat(all(Topics.EXECUTION_RUN_PROGRESSED, EARLY, 0)).isEmpty();
        assertThat(all(Topics.EXECUTION_RUN_COMPLETED, EARLY, 0)).isEmpty();
    }
}
