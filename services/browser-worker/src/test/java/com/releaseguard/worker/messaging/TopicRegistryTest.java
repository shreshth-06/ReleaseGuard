package com.releaseguard.worker.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class TopicRegistryTest {

    private static final Path EVENTS = Path.of(System.getProperty("contracts.dir"), "events");

    @Test
    void constantsMatchTheRegistry() throws Exception {
        var registry = JsonMapper.builder().build().readTree(Files.readString(EVENTS.resolve("topics.json")));
        var expected = new TreeSet<String>();
        for (var topic : registry.get("topics")) {
            String name = topic.get("name").asString();
            assertThat(name).matches("rg\\.(execution|failure|worker|diagnostic)\\.[a-z-]+\\.[a-z-]+\\.v[1-9][0-9]*");
            assertThat(Topics.dlqFor(name)).isEqualTo(topic.get("dlq").asString());
            assertThat(Topics.eventTypeFor(name)).isEqualTo(topic.get("eventType").asString());
            assertThat(EVENTS.resolve(topic.get("schema").asString())).exists();
            boolean used = topic.get("producers").toString().contains(EventContracts.PRODUCER)
                    || topic.get("consumers").toString().contains(EventContracts.PRODUCER);
            if (used) {
                expected.add(name);
            }
        }
        assertThat(new TreeSet<>(Topics.ALL)).isEqualTo(expected);
    }

    @Test
    void refusesToDeadLetterADeadLetter() {
        assertThatThrownBy(() -> Topics.dlqFor("rg.dlq.execution.run.requested.v1"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
