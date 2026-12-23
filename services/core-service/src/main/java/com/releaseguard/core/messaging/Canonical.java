package com.releaseguard.core.messaging;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

public final class Canonical {

    private static final JsonMapper JSON = JsonMapper.builder().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();

    private Canonical() {
    }

    static byte[] bytes(Object value) {
        return JSON.writeValueAsString(value).getBytes(StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    static byte[] signedPart(String event) {
        Map<String, Object> map = JSON.readValue(event, Map.class);
        ((Map<String, Object>) map.get("payload")).remove("signature");
        return bytes(map);
    }
}
