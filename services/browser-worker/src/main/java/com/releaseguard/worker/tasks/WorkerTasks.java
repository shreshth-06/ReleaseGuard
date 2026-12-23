package com.releaseguard.worker.tasks;

import com.microsoft.playwright.PlaywrightException;
import com.releaseguard.worker.browser.BrowserSession;
import com.releaseguard.worker.browser.Discovery;
import com.releaseguard.worker.browser.PagePolicy;
import com.releaseguard.worker.browser.Refused;
import com.releaseguard.worker.browser.Secrets;
import com.releaseguard.worker.browser.TargetGuard;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class WorkerTasks {

    public record Part(int part, int partCount, boolean succeeded, String diagnosticCode, String buildLabel, Map<String, Object> route) {
    }

    private static final Duration CHECK_LIMIT = Duration.ofSeconds(40);
    private static final Duration DISCOVERY_LIMIT = Duration.ofMinutes(4);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final TargetGuard guard;
    private final UnaryOperator<String> environment;
    private final Duration discoveryLimit;

    @Autowired
    WorkerTasks(TargetGuard guard) {
        this(guard, System::getenv, DISCOVERY_LIMIT);
    }

    public WorkerTasks(TargetGuard guard, UnaryOperator<String> environment, Duration discoveryLimit) {
        this.guard = guard;
        this.environment = environment;
        this.discoveryLimit = discoveryLimit;
    }

    public void run(JsonNode payload, Consumer<Part> results) {
        if (payload.get("type").asString().equals("HEALTH_CHECK")) {
            results.accept(new Part(1, 1, true, null, null, null));
            return;
        }
        JsonNode env = payload.get("environment");
        String origin = env.get("baseUrl").asString();
        String health = env.path("healthCheckPath").asString(null);
        List<String> routes = env.get("allowedRoutePrefixes").valueStream().map(JsonNode::asString).toList();
        var policy = new PagePolicy(origin, routes, health);
        try {
            var target = guard.check(origin);
            if (payload.get("type").asString().equals("DISCOVERY")) {
                discover(payload, env, target, policy, health, routes, results);
            } else {
                try (var session = new BrowserSession(target, policy, CHECK_LIMIT)) {
                    results.accept(check(session, policy, health, routes));
                }
            }
        } catch (Refused e) {
            results.accept(new Part(1, 1, false, e.code(), null, null));
        } catch (PlaywrightException e) {
            results.accept(new Part(1, 1, false, "BROWSER_FAILED", null, null));
        }
    }

    private static Part check(BrowserSession session, PagePolicy policy, String health, List<String> routes) {
        if (health != null) {
            return new Part(1, 1, true, null, buildLabel(session.health(health)), null);
        }
        var page = session.open(false);
        try {
            session.visit(page, routes.getFirst(), false);
            return new Part(1, 1, true, null, null, null);
        } finally {
            session.end(page);
        }
    }

    private void discover(JsonNode payload, JsonNode env, TargetGuard.Target target, PagePolicy policy, String health,
                          List<String> routes, Consumer<Part> results) {
        Map<String, String> refs = new HashMap<>();
        env.path("dataRefs").properties().forEach(e -> refs.put(e.getKey(), e.getValue().asString()));
        var secrets = new Secrets(refs, environment);
        var journeys = payload.path("journeys").valueStream().toList();
        int count = routes.size() + journeys.size();
        String snapshot = payload.get("snapshotId").asString();
        try (var session = new BrowserSession(target, policy, discoveryLimit)) {
            String build = health == null ? null : buildLabel(session.health(health));
            var discovery = new Discovery(session, secrets);
            for (int i = 0; i < count; i++) {
                int part = i + 1;
                var page = i < routes.size() ? discovery.route(routes.get(i), part * 1000)
                        : discovery.journey(journeys.get(i - routes.size()).get("stateKey").asString(),
                                journeys.get(i - routes.size()).get("steps"), part * 1000);
                results.accept(new Part(part, count, !page.failed(), null, build, contract(snapshot, page)));
            }
        }
    }

    private static Map<String, Object> contract(String snapshotId, Discovery.PageResult page) {
        Map<String, Object> route = new HashMap<>();
        route.put("schemaVersion", 1);
        route.put("snapshotId", snapshotId);
        route.put("route", page.route());
        route.put("stateKey", page.stateKey());
        route.put("status", page.failed() ? "FAILED" : "SUCCEEDED");
        List<Map<String, Object>> elements = new ArrayList<>(page.elements());
        String code = page.errorCode();
        while (JSON.writeValueAsBytes(elements).length > 240_000) {
            elements = elements.subList(0, elements.size() * 9 / 10);
            code = "ELEMENT_LIMIT_REACHED";
        }
        route.put("elements", elements);
        if (code != null) {
            route.put("errorCode", code);
        }
        return route;
    }

    public static String buildLabel(String health) {
        try {
            JsonNode json = JSON.readTree(health);
            String label = json.path("build").asString(json.path("version").asString(""));
            return label.matches("[\\x20-\\x7e]{1,120}") ? label : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
