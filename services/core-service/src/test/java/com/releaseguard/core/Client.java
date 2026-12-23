package com.releaseguard.core;

import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class Client {

    record Reply(int status, JsonNode body, HttpResponse<String> raw) {
        String code() {
            return body.path("code").asString("");
        }

        String at(String pointer) {
            return body.at(pointer).asString("");
        }

        boolean hasFieldError(String field, String code) {
            return body.path("fieldErrors").valueStream()
                    .anyMatch(e -> e.path("field").asString().equals(field) && e.path("code").asString().equals(code));
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    final CookieManager cookies = new CookieManager();
    private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
    private final String base;
    boolean sendCsrf = true;
    String source;
    String key;

    Client(int port) {
        base = "http://localhost:" + port;
    }

    String cookie(String name) {
        return cookies.getCookieStore().getCookies().stream().filter(c -> c.getName().equals(name))
                .map(HttpCookie::getValue).findFirst().orElse(null);
    }

    Reply get(String path) {
        return send("GET", path, null);
    }

    Reply post(String path, Object body) {
        return send("POST", path, body);
    }

    Reply patch(String path, Object body) {
        return send("PATCH", path, body);
    }

    Reply send(String method, String path, Object body) {
        try {
            if (!method.equals("GET") && cookie("XSRF-TOKEN") == null) {
                get("/api/v1/auth/me");
            }
            var request = HttpRequest.newBuilder(URI.create(base + path)).header("Content-Type", "application/json")
                    .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                            : HttpRequest.BodyPublishers.ofString(body instanceof String s ? s : JSON.writeValueAsString(body)));
            if (sendCsrf && cookie("XSRF-TOKEN") != null) {
                request.header("X-XSRF-TOKEN", cookie("XSRF-TOKEN"));
            }
            if (source != null) {
                request.header("X-Forwarded-For", source);
            }
            if (key != null) {
                request.header("Idempotency-Key", key);
            }
            var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            var problems = OpenApi.violations(method, path, response.statusCode(), response.body());
            if (!problems.isEmpty()) {
                throw new AssertionError(method + " " + path + " breaks the API contract: " + problems);
            }
            return new Reply(response.statusCode(), response.body().isEmpty() || !response.headers().firstValue("Content-Type").orElse("").startsWith("application/json") ? JSON.createObjectNode()
                    : JSON.readTree(response.body()), response);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    Reply login(String email, String password) {
        return post("/api/v1/auth/login", Map.of("email", email, "password", password));
    }
}
