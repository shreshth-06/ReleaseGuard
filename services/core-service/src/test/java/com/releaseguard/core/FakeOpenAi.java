package com.releaseguard.core;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.function.UnaryOperator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

public final class FakeOpenAi implements AutoCloseable {

    public record Request(String method, String path, Map<String, List<String>> headers, JsonNode body) {
        public String prompt() {
            for (JsonNode item : body.path("input")) {
                if (item.path("role").asString("").equals("user")) {
                    return item.path("content").isString() ? item.path("content").asString() : item.path("content").path(0).path("text").asString();
                }
            }
            throw new AssertionError("No user message in " + body);
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    public final List<Request> requests = new CopyOnWriteArrayList<>();
    private final Queue<UnaryOperator<String>> next = new ConcurrentLinkedQueue<>();
    private final HttpServer server;

    public FakeOpenAi() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.setExecutor(Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory()));
        server.createContext("/", exchange -> {
            try (exchange) {
                var request = new Request(exchange.getRequestMethod(), exchange.getRequestURI().getPath(), Map.copyOf(exchange.getRequestHeaders()),
                        JSON.readTree(exchange.getRequestBody().readAllBytes()));
                requests.add(request);
                var answer = next.poll();
                JsonNode reply = JSON.readTree(answer == null ? file("server-error") : answer.apply(request.prompt()));
                Thread.sleep(reply.path("delaySeconds").asInt() * 1000L);
                reply.path("headers").properties().forEach(h -> exchange.getResponseHeaders().set(h.getKey(), h.getValue().asString()));
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                byte[] body = reply.path("body").toString().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(reply.path("status").asInt(), body.length);
                exchange.getResponseBody().write(body);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
    }

    public String address() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    public void answers(String... names) {
        requests.clear();
        next.clear();
        List.of(names).forEach(name -> next.add(prompt -> file(name)));
    }

    public void thenSays(UnaryOperator<String> answer) {
        next.add(prompt -> {
            JsonNode reply = JSON.readTree(file("success"));
            ((ObjectNode) reply.at("/body/output/0/content/0")).put("text", answer.apply(prompt));
            return reply.toString();
        });
    }

    private static String file(String name) {
        try (var in = FakeOpenAi.class.getResourceAsStream("/openai/" + name + ".json")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
