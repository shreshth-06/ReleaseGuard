package com.releaseguard.worker.runs;

import com.releaseguard.worker.browser.BrowserSession;
import com.releaseguard.worker.browser.CaseRunner;
import com.releaseguard.worker.browser.PagePolicy;
import com.releaseguard.worker.browser.Refused;
import com.releaseguard.worker.browser.SecretScanner;
import com.releaseguard.worker.browser.Secrets;
import com.releaseguard.worker.browser.TargetGuard;
import com.releaseguard.worker.tasks.WorkerTasks;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
public class RunExecutor {

    public interface Reporter {
        void started();

        void step(String versionId, int attempt, CaseRunner.StepResult step);

        void test(JsonNode test, int attempt, CaseRunner.Result result, List<Map<String, Object>> artifacts);

        void completed(String status, Instant startedAt, Map<String, Integer> counts, int attempts, String errorCode, String buildLabel);
    }

    public static final class Stop {
        private volatile String reason;
        private volatile BrowserSession session;

        public synchronized void now(String code) {
            if (reason == null) {
                reason = code;
            }
            if (session != null) {
                session.abort(reason);
            }
        }

        private synchronized void use(BrowserSession next) {
            session = next;
            if (next != null && reason != null) {
                next.abort(reason);
            }
        }
    }

    private static final Logger log = LoggerFactory.getLogger(RunExecutor.class);
    private static final Map<String, String> COUNTED = Map.of("PASSED", "passed", "FAILED", "failed", "ERROR", "error", "SKIPPED", "skipped", "TIMED_OUT", "timedOut", "CANCELLED", "cancelled");
    private static final Duration HEALTH_LIMIT = Duration.ofSeconds(40);

    private final TargetGuard guard;
    private final EvidenceKeeper keeper;
    private final UnaryOperator<String> environment;

    @Autowired
    RunExecutor(TargetGuard guard, EvidenceKeeper keeper) {
        this(guard, keeper, System::getenv);
    }

    public RunExecutor(TargetGuard guard, EvidenceKeeper keeper, UnaryOperator<String> environment) {
        this.guard = guard;
        this.keeper = keeper;
        this.environment = environment;
    }

    public void execute(String workspaceId, JsonNode payload, Reporter reporter, Stop stop) {
        Instant started = Instant.now();
        Instant deadline = started.plusSeconds(payload.get("overallTimeoutSeconds").asLong());
        reporter.started();
        List<JsonNode> tests = payload.get("testCases").valueStream().toList();
        Map<String, Integer> counts = new HashMap<>();
        COUNTED.values().forEach(name -> counts.put(name, 0));
        int attempts = 0;
        int done = 0;
        String build = null;
        String status = null;
        String code = null;
        boolean cut = false;
        try {
            JsonNode env = payload.get("environment");
            String origin = env.get("baseUrl").asString();
            String health = env.path("healthCheckPath").asString(null);
            List<String> routes = env.get("allowedRoutePrefixes").valueStream().map(JsonNode::asString).toList();
            PagePolicy policy = new PagePolicy(origin, routes, health);
            Map<String, String> refs = new TreeMap<>();
            env.path("dataRefs").properties().forEach(e -> refs.put(e.getKey(), e.getValue().asString()));
            Secrets secrets = new Secrets(refs, environment);
            SecretScanner scanner = new SecretScanner(secrets.all());
            TargetGuard.Target target = guard.check(origin);
            build = answer(target, policy, health, routes.getFirst(), stop);
            var options = new CaseRunner.Options(payload.get("stepTimeoutSeconds").asInt(), payload.get("captureScreenshots").asBoolean(), payload.get("captureTrace").asBoolean(),
                    payload.get("captureConsoleNetworkSummary").asBoolean());
            for (JsonNode test : tests) {
                if (stop.reason != null || !Instant.now().isBefore(deadline)) {
                    break;
                }
                String version = test.get("testCaseVersionId").asString();
                String last = null;
                for (int attempt = 1; attempt <= 1 + payload.get("retryCount").asInt(); attempt++) {
                    if (attempt > 1 && (stop.reason != null || !Instant.now().isBefore(deadline))) {
                        break;
                    }
                    int number = attempt;
                    CaseRunner.Result result;
                    try (var session = new BrowserSession(target, policy, Duration.between(Instant.now(), deadline).plusSeconds(1))) {
                        stop.use(session);
                        result = new CaseRunner(session, policy, secrets, options, deadline).run(test.get("plan"), step -> reporter.step(version, number, step));
                    } finally {
                        stop.use(null);
                    }
                    var files = keeper.keep(workspaceId + "/" + payload.get("runId").asString() + "/" + version + "/" + attempt, result.evidence(), scanner);
                    reporter.test(test, attempt, result, files);
                    attempts++;
                    last = result.status();
                    cut = result.failure() != null && "RUN_TIME_LIMIT".equals(result.failure().get("errorType"));
                    if (last.equals("PASSED") || last.equals("CANCELLED")) {
                        break;
                    }
                }
                counts.merge(COUNTED.get(last), 1, Integer::sum);
                done++;
            }
        } catch (Refused e) {
            status = "ERROR";
            code = e.code();
        }
        if (stop.reason != null) {
            status = stop.reason.equals("CANCELLED") ? "CANCELLED" : "ERROR";
            code = stop.reason.equals("CANCELLED") ? null : stop.reason;
        } else if (status == null && (cut || done < tests.size())) {
            status = "TIMED_OUT";
            code = "RUN_TIME_LIMIT";
        } else if (status == null) {
            status = counts.get("error") > 0 ? "ERROR" : counts.get("failed") + counts.get("timedOut") > 0 ? "FAILED" : "PASSED";
        }
        counts.merge("CANCELLED".equals(status) ? "cancelled" : "skipped", tests.size() - done, Integer::sum);
        log.info("Run {} ended: {}{}", payload.get("runId").asString(), status, code == null ? "" : " " + code);
        reporter.completed(status, started, new LinkedHashMap<>(counts), attempts, code, build);
    }

    private static String answer(TargetGuard.Target target, PagePolicy policy, String health, String firstRoute, Stop stop) {
        try (var session = new BrowserSession(target, policy, HEALTH_LIMIT)) {
            stop.use(session);
            if (health != null) {
                return WorkerTasks.buildLabel(session.health(health));
            }
            var page = session.open(false);
            session.visit(page, firstRoute, false);
            return null;
        } finally {
            stop.use(null);
        }
    }
}
