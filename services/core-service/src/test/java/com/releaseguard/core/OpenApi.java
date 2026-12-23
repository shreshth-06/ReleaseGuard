package com.releaseguard.core;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class OpenApi {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String ID = "https://releaseguard.local/openapi";
    private static final JsonNode SPEC = load();
    private static final SchemaRegistry REGISTRY = SchemaRegistry.withDefaultDialect(
            SpecificationVersion.DRAFT_2020_12, b -> b.schemas(Map.of(ID, JSON.writeValueAsString(SPEC))));

    private OpenApi() {
    }

    private static JsonNode load() {
        try {
            return JSON.valueToTree(new Yaml().load(Files.readString(Path.of("../../contracts/openapi/core-v1.yaml"))));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    static List<String> violations(String method, String path, int status, String body) {
        String plain = path.split("\\?")[0].replaceFirst("^/api/v1", "");
        for (var item : SPEC.path("paths").properties()) {
            if (!plain.matches(item.getKey().replaceAll("\\{\\w+}", "[^/]+"))) {
                continue;
            }
            JsonNode operation = item.getValue().path(method.toLowerCase());
            if (operation.isMissingNode()) {
                continue;
            }
            JsonNode success = operation.path("responses").path(String.valueOf(status));
            if (status < 400 && success.isMissingNode()) {
                return List.of("status " + status + " is not in the contract");
            }
            String pointer = status >= 400 ? "/components/schemas/ApiError"
                    : success.path("content").isMissingNode() ? null
                    : "/paths/" + item.getKey().replace("/", "~1").replace("{", "%7B").replace("}", "%7D") + "/"
                            + method.toLowerCase() + "/responses/" + status + "/content/application~1json/schema";
            if (status < 400 && success.has("content") && !success.path("content").has("application/json")) {
                return List.of();
            }
            if (pointer == null) {
                return body.isEmpty() ? List.of() : List.of("a body that the contract does not mention");
            }
            return REGISTRY.getSchema(SchemaLocation.of(ID + "#" + pointer)).validate(body, InputFormat.JSON).stream()
                    .map(e -> e.getInstanceLocation() + " " + e.getMessage()).toList();
        }
        return List.of();
    }
}
