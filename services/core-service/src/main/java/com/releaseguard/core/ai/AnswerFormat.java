package com.releaseguard.core.ai;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

final class AnswerFormat {

    static final String TESTS = "ai-test-answer.v1";
    static final String INVESTIGATION = "ai-investigation-answer.v1";

    private AnswerFormat() {
    }

    static String forProvider(String name) {
        try {
            JsonMapper json = JsonMapper.builder().build();
            var schema = (ObjectNode) json.readTree(new ClassPathResource("contracts/json-schema/" + name + ".schema.json")
                    .getContentAsString(StandardCharsets.UTF_8));
            schema.remove("$schema");
            schema.remove("$id");
            schema.remove("title");
            return json.writeValueAsString(schema);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
