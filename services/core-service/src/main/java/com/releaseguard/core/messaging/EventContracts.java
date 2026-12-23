package com.releaseguard.core.messaging;

import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class EventContracts {

    public static final String PRODUCER = "core-service";
    private static final String BASE = "https://releaseguard.local/contracts/";

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final SchemaRegistry registry;

    public EventContracts() {
        Map<String, String> schemas = new HashMap<>();
        try {
            for (Resource file : new PathMatchingResourcePatternResolver()
                    .getResources("classpath*:contracts/**/*.schema.json")) {
                String text = file.getContentAsString(StandardCharsets.UTF_8);
                schemas.put(mapper.readTree(text).get("$id").asString(), text);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot load contract schemas", e);
        }
        if (schemas.isEmpty()) {
            throw new IllegalStateException("No contract schemas on the classpath");
        }
        // Shreshth :: Only packaged schemas are known, so a $ref can never trigger a network fetch.
        this.registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
                builder -> builder.schemas(schemas));
    }

    public List<String> violations(String name, String json) {
        Schema schema = registry.getSchema(SchemaLocation.of(BASE + name + ".schema.json"));
        return schema.validate(json, InputFormat.JSON).stream()
                .map(EventContracts::describe).toList();
    }

    public JsonNode parse(String topic, String json) {
        List<String> violations;
        try {
            violations = violations("events/" + topic, json);
        } catch (RuntimeException e) {
            throw new ContractViolationException("Unreadable event on " + topic);
        }
        if (!violations.isEmpty()) {
            throw new ContractViolationException("Invalid event on " + topic + ": "
                    + violations.stream().limit(5).collect(Collectors.joining("; ")));
        }
        return mapper.readTree(json);
    }

    public String build(String topic, UUID correlationId, UUID causationId, UUID workspaceId,
                        String idempotencyKey, Map<String, Object> payload) {
        return build(topic, correlationId, causationId, workspaceId, idempotencyKey, payload, UnaryOperator.identity());
    }

    String build(String topic, UUID correlationId, UUID causationId, UUID workspaceId, String idempotencyKey,
                 Map<String, Object> payload, UnaryOperator<Map<String, Object>> finish) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("eventId", UUID.randomUUID().toString());
        event.put("eventType", Topics.eventTypeFor(topic));
        event.put("schemaVersion", 1);
        event.put("occurredAt", Instant.now().truncatedTo(ChronoUnit.MILLIS).toString());
        event.put("producer", PRODUCER);
        event.put("correlationId", correlationId.toString());
        event.put("causationId", causationId == null ? null : causationId.toString());
        event.put("workspaceId", workspaceId.toString());
        event.put("idempotencyKey", idempotencyKey);
        event.put("payload", payload);
        String json = mapper.writeValueAsString(finish.apply(event));
        parse(topic, json);
        return json;
    }

    private static String describe(Error error) {
        return error.getInstanceLocation() + " fails " + error.getKeyword();
    }
}
