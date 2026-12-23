package com.releaseguard.worker.runs;

import com.releaseguard.worker.browser.BrowserSession;
import com.releaseguard.worker.browser.CaseRunner;
import com.releaseguard.worker.browser.PagePolicy;
import com.releaseguard.worker.browser.Secrets;
import com.releaseguard.worker.browser.TargetGuard;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class FailureCollector {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<String> ROUTES = List.of("/login", "/register", "/products", "/cart", "/checkout");

    public static void main(String[] args) throws Exception {
        int part = Integer.parseInt(args[1]);
        int parts = Integer.parseInt(args[2]);
        JsonNode scenarios = JSON.readTree(Files.readString(Path.of(args[0])));
        try (var pool = Executors.newFixedThreadPool(3)) {
            for (int i = part; i < scenarios.size(); i += parts) {
                JsonNode scenario = scenarios.get(i);
                pool.submit(() -> System.out.println("ROW " + JSON.writeValueAsString(run(scenario))));
            }
        }
    }

    private static Map<String, Object> run(JsonNode scenario) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", scenario.get("id").asString());
        try {
            String host = scenario.get("host").asString();
            String origin = "http://" + host + ":" + scenario.path("port").asInt(3001);
            List<String> routes = scenario.has("routes") ? scenario.get("routes").valueStream().map(JsonNode::asString).toList() : ROUTES;
            var policy = new PagePolicy(origin, routes, "/health");
            var secrets = new Secrets(Map.of("QA_EMAIL", "env:RG_QA_EMAIL", "QA_PASSWORD", "env:RG_QA_PASSWORD"),
                    scenario.path("noAccount").asBoolean(false) ? name -> null : System::getenv);
            try (var session = new BrowserSession(new TargetGuard(origin, host, InetAddress::getAllByName).check(origin), policy, Duration.ofSeconds(150))) {
                var result = new CaseRunner(session, policy, secrets, new CaseRunner.Options(60, false, false, false), Instant.now().plusSeconds(140)).run(scenario.get("plan"), s -> {
                });
                row.put("status", result.status());
                row.put("failure", result.failure());
            }
        } catch (RuntimeException e) {
            row.put("status", "NOT_RUN");
            row.put("problem", String.valueOf(e.getMessage()));
        }
        return row;
    }

    private FailureCollector() {
    }
}
