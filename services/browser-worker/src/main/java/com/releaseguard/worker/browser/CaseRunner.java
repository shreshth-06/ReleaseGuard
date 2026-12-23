package com.releaseguard.worker.browser;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.PlaywrightException;
import com.microsoft.playwright.Request;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.Tracing;
import com.microsoft.playwright.options.SelectOption;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class CaseRunner {

    public record Options(int stepTimeoutSeconds, boolean screenshots, boolean trace, boolean summary) {
    }

    public record StepResult(String stepKey, int sequence, String action, String status, Instant startedAt, long durationMs, String expected, String actual,
                             String errorType, String message, Integer matches) {
    }

    public record Captured(String type, String stepKey, String contentType, byte[] content, String reason) {
    }

    public record Result(String status, Instant startedAt, Instant completedAt, List<StepResult> steps, Map<String, Object> failure, List<Captured> evidence) {
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int MOST_LINES = 1_000;
    private static final int CLIP = 300;

    private final BrowserSession session;
    private final PagePolicy policy;
    private final Secrets secrets;
    private final Options options;
    private final Instant deadline;

    private final List<Captured> evidence = new ArrayList<>();
    private final List<String> console = new ArrayList<>();
    private final List<Map<String, Object>> network = new ArrayList<>();
    private final Map<String, Integer> statuses = new TreeMap<>();
    private final Map<Request, Integer> answered = new IdentityHashMap<>();
    private final List<Locator> secretFields = new ArrayList<>();
    private int consoleErrors;
    private boolean networkFailure;
    private boolean tracing;
    private boolean signingIn;
    private Page page;

    public CaseRunner(BrowserSession session, PagePolicy policy, Secrets secrets, Options options, Instant deadline) {
        this.session = session;
        this.policy = policy;
        this.secrets = secrets;
        this.options = options;
        this.deadline = deadline;
    }

    private static final class Ended extends RuntimeException {
        private final String status;
        private final String type;
        private final String actual;
        private final Integer matches;

        private Ended(String status, String type, String message, String actual, Integer matches) {
            super(message);
            this.status = status;
            this.type = type;
            this.actual = actual;
            this.matches = matches;
        }
    }

    private record Seen(String actual, Integer matches) {
    }

    public Result run(JsonNode plan, Consumer<StepResult> progress) {
        Instant started = Instant.now();
        List<JsonNode> all = new ArrayList<>(plan.get("steps").valueStream().toList());
        all.addAll(plan.get("expectedAssertions").valueStream().toList());
        List<StepResult> results = new ArrayList<>();
        StepResult failed = null;
        try {
            page = session.open(false);
            watch();
            if (options.trace()) {
                // Shreshth :: Snapshots, network and sources stay off: a trace could otherwise store secrets.
                page.context().tracing().start(new Tracing.StartOptions().setSnapshots(false).setScreenshots(false).setSources(false));
                tracing = true;
            }
        } catch (RuntimeException e) {
            failed = new StepResult(all.getFirst().get("stepKey").asString(), 1, all.getFirst().get("action").asString(), status(session.problem(e).code()), started,
                    0, null, null, session.problem(e).code(), "The browser did not open a page.", null);
            results.add(failed);
        }
        for (int i = results.size(); i < all.size(); i++) {
            JsonNode step = all.get(i);
            if (failed != null) {
                results.add(new StepResult(step.get("stepKey").asString(), i + 1, step.get("action").asString(), failed.status().equals("CANCELLED") ? "CANCELLED" : "SKIPPED", Instant.now(),
                        0, clip(expected(step)), null, null, null, null));
                continue;
            }
            StepResult result = carryOut(step, i + 1);
            results.add(result);
            progress.accept(result);
            if (!result.status().equals("PASSED")) {
                failed = result;
            }
        }
        Instant completed = Instant.now();
        Map<String, Object> failure = failed == null ? null : describe(failed, Duration.between(started, completed).toMillis());
        capture(failed);
        return new Result(failed == null ? "PASSED" : failed.status(), started, completed, results, failure, evidence);
    }

    private StepResult carryOut(JsonNode step, int sequence) {
        String key = step.get("stepKey").asString();
        String action = step.get("action").asString();
        Instant started = Instant.now();
        long begin = System.nanoTime();
        int seconds = Math.min(step.get("timeoutSeconds").asInt(), options.stepTimeoutSeconds());
        String expected = clip(expected(step));
        Duration left = Duration.between(Instant.now(), deadline);
        Duration most = Duration.ofSeconds(seconds + 10L);
        session.limit(left.compareTo(most) < 0 ? left : most);
        String status = "PASSED";
        String type = null;
        String message = null;
        Seen seen = new Seen(null, null);
        try {
            if (left.isNegative()) {
                throw new Refused("TIME_LIMIT_REACHED");
            }
            boolean private_ = step.has("valueRef") || step.has("expectedValueRef");
            if (private_) {
                stopTracing(key);
                signingIn = true;
            }
            seen = perform(step, seconds * 1000.0);
            if (session.over()) {
                throw new Refused("BROWSER_FAILED");
            }
            if (signingIn && !showsSecret()) {
                signingIn = false;
                resumeTracing();
            }
        } catch (Ended e) {
            status = e.status;
            type = e.type;
            message = e.getMessage();
            seen = new Seen(e.actual, e.matches);
        } catch (RuntimeException e) {
            String code = session.problem(e).code();
            boolean late = code.equals("TIME_LIMIT_REACHED");
            status = status(code);
            type = late ? Instant.now().isBefore(deadline) ? "STEP_TIME_LIMIT" : "RUN_TIME_LIMIT" : code.equals("TIMEOUT") ? action.equals("NAVIGATE") ? "NAVIGATION_TIMEOUT" : "ACTION_TIMEOUT" : code;
            message = explain(type);
            networkFailure |= code.equals("CONNECTION_FAILED");
            if (type.equals("NAVIGATION_TIMEOUT") && !session.over()) {
                page.context().newCDPSession(page).send("Page.stopLoading");
            }
        }
        return new StepResult(key, sequence, action, status, started, (System.nanoTime() - begin) / 1_000_000, expected, clip(seen.actual()), type, clip(message), seen.matches());
    }

    private static String status(String code) {
        return switch (code) {
            case "CANCELLED", "WORKER_STOPPED" -> "CANCELLED";
            case "TIMEOUT", "TIME_LIMIT_REACHED" -> "TIMED_OUT";
            default -> code.startsWith("HTTP_") ? "FAILED" : "ERROR";
        };
    }

    private static String explain(String type) {
        if (type.startsWith("HTTP_")) {
            return "The page answered with status " + type.substring(5) + ".";
        }
        return switch (type) {
            case "ACTION_TIMEOUT" -> "The element was there, but the action could not be carried out in time.";
            case "NAVIGATION_TIMEOUT" -> "The page did not load in time.";
            case "STEP_TIME_LIMIT" -> "The page stopped answering, so the browser was ended.";
            case "RUN_TIME_LIMIT" -> "The time limit of the whole run was reached.";
            case "CONNECTION_FAILED" -> "The application could not be reached.";
            case "REDIRECT_BLOCKED" -> "The page led to an address outside the approved target.";
            case "PAGE_NOT_ALLOWED" -> "The page is outside this environment's allowed routes.";
            case "REFERENCE_MISSING" -> "The Worker has no value for this test account reference.";
            case "CANCELLED" -> "The run was cancelled.";
            case "WORKER_STOPPED" -> "The Worker was stopped.";
            default -> "The browser could not carry out this step.";
        };
    }

    private Seen perform(JsonNode step, double timeout) {
        String action = step.get("action").asString();
        switch (action) {
            case "NAVIGATE" -> {
                Response response = session.visit(page, step.get("relativePath").asString(), false, timeout);
                session.settle(page);
                return new Seen("Status " + response.status() + " at " + session.path(page), null);
            }
            case "SCREENSHOT" -> {
                picture(step.get("stepKey").asString(), true);
                return new Seen(null, null);
            }
            case "ASSERT_URL_PATH" -> {
                String wanted = step.get("expectedPath").asString();
                return until(timeout, () -> {
                    String path = session.path(page);
                    String now = wanted.contains("?") && page.url().contains("?") ? path + "?" + page.url().split("[?]", 2)[1].split("#", 2)[0] : path;
                    return now.equals(wanted) ? new Seen(now, null) : mismatch(now, null);
                });
            }
            default -> {
            }
        }
        JsonNode l = step.get("locator");
        Locator target = new Located(l.get("strategy").asString(), l.path("role").asString(null), l.get("value").asString()).on(page);
        if (action.equals("ASSERT_COUNT")) {
            int wanted = step.get("expectedCount").asInt();
            return until(timeout, () -> {
                int now = target.count();
                return now == wanted ? new Seen(String.valueOf(now), now) : mismatch(String.valueOf(now), now);
            });
        }
        if (action.startsWith("ASSERT_")) {
            return until(timeout, () -> compare(step, action, one(target)));
        }
        long end = System.nanoTime() + (long) (timeout * 1e6);
        until(timeout, () -> {
            if (!one(target).isVisible()) {
                throw new Ended("FAILED", "NOT_VISIBLE", "The element exists but cannot be seen.", "hidden", 1);
            }
            return null;
        });
        double left = Math.max(500, (end - System.nanoTime()) / 1e6);
        switch (action) {
            case "CLICK" -> target.click(new Locator.ClickOptions().setTimeout(left));
            case "FILL" -> {
                if (step.has("valueRef")) {
                    secretFields.add(target);
                }
                target.fill(step.has("valueRef") ? secrets.get(step.get("valueRef").asString()) : step.get("literal").asString(), new Locator.FillOptions().setTimeout(left));
                return new Seen(null, 1);
            }
            case "SELECT_OPTION" -> {
                String value = step.at("/option/value").asString();
                SelectOption option = new SelectOption();
                target.selectOption(step.at("/option/by").asString().equals("LABEL") ? option.setLabel(value) : option.setValue(value), new Locator.SelectOptionOptions().setTimeout(left));
            }
            case "CHECK" -> target.check(new Locator.CheckOptions().setTimeout(left));
            case "UNCHECK" -> target.uncheck(new Locator.UncheckOptions().setTimeout(left));
            case "WAIT_FOR_VISIBLE" -> {
                return new Seen("visible", 1);
            }
            default -> throw new Refused("ACTION_NOT_ALLOWED");
        }
        session.settle(page);
        return new Seen(null, 1);
    }

    private static Locator one(Locator target) {
        int count = target.count();
        if (count == 0) {
            throw new Ended("FAILED", "LOCATOR_NOT_FOUND", "No element matches.", "0 matches", 0);
        }
        if (count > 1) {
            throw new Ended("FAILED", "LOCATOR_AMBIGUOUS", count + " elements match, so none was chosen.", count + " matches", count);
        }
        return target;
    }

    private Seen compare(JsonNode step, String action, Locator target) {
        double quick = 1_000;
        switch (action) {
            case "ASSERT_VISIBLE" -> {
                if (!target.isVisible()) {
                    throw new Ended("FAILED", "NOT_VISIBLE", "The element exists but cannot be seen.", "hidden", 1);
                }
                return new Seen("visible", 1);
            }
            case "ASSERT_TEXT" -> {
                String text = spaces(target.textContent(new Locator.TextContentOptions().setTimeout(quick)));
                String wanted = spaces(step.get("expectedText").asString());
                boolean good = step.path("matchMode").asString("EXACT").equals("CONTAINS") ? text.contains(wanted) : text.equals(wanted);
                return good ? new Seen(text, 1) : mismatch(text, 1);
            }
            case "ASSERT_VALUE" -> {
                String value = target.inputValue(new Locator.InputValueOptions().setTimeout(quick));
                if (step.has("expectedValueRef")) {
                    boolean good = value.equals(secrets.get(step.get("expectedValueRef").asString()));
                    return good ? new Seen("the expected value", 1) : mismatch("another value", 1);
                }
                return value.equals(step.get("expectedValue").asString()) ? new Seen(value, 1) : mismatch(value, 1);
            }
            default -> throw new Refused("ACTION_NOT_ALLOWED");
        }
    }

    private static Seen mismatch(String actual, Integer matches) {
        throw new Ended("FAILED", "ASSERTION_MISMATCH", "The page shows something else.", actual, matches);
    }

    private static String spaces(String text) {
        return text == null ? "" : text.strip().replaceAll("\\s+", " ");
    }

    private interface Look {
        Seen now();
    }

    private Seen until(double timeout, Look look) {
        long end = System.nanoTime() + (long) (timeout * 1e6);
        while (true) {
            RuntimeException problem;
            try {
                return look.now();
            } catch (Ended | PlaywrightException e) {
                problem = e;
            }
            if (System.nanoTime() > end) {
                throw problem;
            }
            page.waitForTimeout(100);
        }
    }

    private static String quoted(String text) {
        return "“" + text + "”";
    }

    private static String expected(JsonNode s) {
        return switch (s.get("action").asString()) {
            case "NAVIGATE" -> "Opens " + s.get("relativePath").asString();
            case "CLICK" -> "Is clicked";
            case "FILL" -> s.has("valueRef") ? "Gets the value of " + s.get("valueRef").asString() : "Gets " + quoted(s.get("literal").asString());
            case "SELECT_OPTION" -> "Selects " + quoted(s.at("/option/value").asString());
            case "CHECK" -> "Is ticked";
            case "UNCHECK" -> "Is not ticked";
            case "WAIT_FOR_VISIBLE", "ASSERT_VISIBLE" -> "Is visible";
            case "ASSERT_TEXT" -> (s.path("matchMode").asString("EXACT").equals("CONTAINS") ? "Contains " : "Says ") + quoted(s.get("expectedText").asString());
            case "ASSERT_URL_PATH" -> "The address is " + s.get("expectedPath").asString();
            case "ASSERT_VALUE" -> s.has("expectedValueRef") ? "Holds the value of " + s.get("expectedValueRef").asString() : "Holds " + quoted(s.get("expectedValue").asString());
            case "ASSERT_COUNT" -> "Is there " + s.get("expectedCount").asInt() + " times";
            case "SCREENSHOT" -> "Takes a picture: " + s.get("label").asString();
            default -> null;
        };
    }

    private String clip(String text) {
        if (text == null) {
            return null;
        }
        String clean = secrets.redact(text).replaceAll("\\p{Cc}", " ");
        return clean.length() <= CLIP ? clean : clean.substring(0, Character.isHighSurrogate(clean.charAt(CLIP - 2)) ? CLIP - 2 : CLIP - 1) + "…";
    }

    private Map<String, Object> describe(StepResult failed, long durationMs) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("failedAction", failed.action());
        map.put("errorType", failed.errorType());
        String actual = failed.actual() == null ? "" : " Expected: " + failed.expected() + ". Actual: " + failed.actual() + ".";
        map.put("errorMessageRedacted", "Step " + failed.stepKey() + ": " + failed.message() + actual);
        map.put("timeout", failed.status().equals("TIMED_OUT"));
        map.put("networkFailure", networkFailure);
        map.put("httpStatusCounts", statuses);
        map.put("consoleErrorCount", consoleErrors);
        map.put("durationMs", durationMs);
        if (failed.matches() != null) {
            map.put("locatorMatchCount", failed.matches());
        }
        return map;
    }

    private void watch() {
        page.onConsoleMessage(m -> {
            consoleErrors += m.type().equals("error") ? 1 : 0;
            line(m.type(), m.text());
        });
        page.onPageError(text -> {
            consoleErrors++;
            line("page error", text);
        });
        page.onResponse(r -> {
            answered.put(r.request(), r.status());
            statuses.merge(r.status() / 100 + "xx", 1, Integer::sum);
        });
        page.onRequestFinished(r -> note(r, null));
        page.onRequestFailed(r -> {
            String why = String.valueOf(r.failure());
            networkFailure |= why.contains("ERR_CONNECTION") || why.contains("ERR_EMPTY_RESPONSE") || why.contains("ERR_ADDRESS");
            note(r, why.contains("BLOCKED_BY_CLIENT") || why.contains("NAME_NOT_RESOLVED") ? "blocked" : "failed");
        });
    }

    private void line(String type, String text) {
        if (console.size() < MOST_LINES) {
            String clean = secrets.redact(text);
            console.add(Instant.now() + " " + type + ": " + (clean.length() > 1_000 ? clean.substring(0, 1_000) + "…" : clean));
        }
    }

    private void note(Request request, String outcome) {
        Integer status = answered.remove(request);
        if (network.size() >= MOST_LINES) {
            return;
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("method", request.method());
        entry.put("path", policy.sameOrigin(request.url()) ? secrets.redact(policy.path(request.url())) : "another address");
        entry.put("type", request.resourceType());
        entry.put("status", status);
        double time = request.timing().responseEnd;
        entry.put("durationMs", time < 0 ? null : Math.round(time));
        if (outcome != null) {
            entry.put("outcome", outcome);
        }
        network.add(entry);
    }

    private boolean showsSecret() {
        return secretFields.stream().anyMatch(field -> {
            try {
                return field.count() > 0 && secrets.clean(field.first().inputValue(new Locator.InputValueOptions().setTimeout(500))) == null
                        && !field.first().inputValue(new Locator.InputValueOptions().setTimeout(500)).isBlank();
            } catch (PlaywrightException e) {
                return true;
            }
        });
    }

    // Shreshth :: Tracing records typed values, so it stops before an account value is used.
    private void stopTracing(String stepKey) {
        if (!tracing) {
            return;
        }
        tracing = false;
        Path file = null;
        try {
            file = Files.createTempFile("trace", ".zip");
            page.context().tracing().stopChunk(new Tracing.StopChunkOptions().setPath(file));
            evidence.add(new Captured("TRACE_ZIP", stepKey, "application/zip", Files.readAllBytes(file), null));
        } catch (IOException | PlaywrightException e) {
            evidence.add(new Captured("TRACE_ZIP", stepKey, null, null, "CAPTURE_FAILED"));
        } finally {
            delete(file);
        }
    }

    private static void delete(Path file) {
        try {
            if (file != null) {
                Files.deleteIfExists(file);
            }
        } catch (IOException e) {
            // Shreshth :: /tmp is memory that ends with the container.
        }
    }

    private void resumeTracing() {
        if (options.trace()) {
            page.context().tracing().startChunk();
            tracing = true;
        }
    }

    private void picture(String stepKey, boolean planned) {
        if (!options.screenshots()) {
            if (planned) {
                evidence.add(new Captured("SCREENSHOT", stepKey, null, null, "CAPTURE_DISABLED"));
            }
            return;
        }
        if (planned && signingIn) {
            evidence.add(new Captured("SCREENSHOT", stepKey, null, null, "SIGN_IN_PHASE"));
            return;
        }
        boolean resume = tracing;
        try {
            stopTracing(stepKey);
            evidence.add(new Captured("SCREENSHOT", stepKey, "image/png", page.screenshot(new Page.ScreenshotOptions().setFullPage(true).setMask(covered()).setMaskColor("#1a2438")
                    .setTimeout(10_000)), null));
        } catch (PlaywrightException e) {
            evidence.add(new Captured("SCREENSHOT", stepKey, null, null, "CAPTURE_FAILED"));
        }
        if (resume && planned) {
            resumeTracing();
        }
    }

    private List<Locator> covered() {
        List<Locator> masks = new ArrayList<>(List.of(page.locator("input[type=password]"), page.locator("iframe, frame, object, embed, canvas, video")));
        masks.addAll(secretFields);
        for (String value : secrets.all()) {
            masks.add(page.getByText(value));
        }
        Locator fields = page.locator("input:not([type=password]):not([type=checkbox]):not([type=radio]):not([type=file]), textarea, select");
        int count = fields.count();
        if (count > 200) {
            throw new PlaywrightException("Too many fields to check");
        }
        for (int i = 0; i < count; i++) {
            String value = fields.nth(i).inputValue(new Locator.InputValueOptions().setTimeout(1_000));
            if (!value.isBlank() && secrets.clean(value) == null) {
                masks.add(fields.nth(i));
            }
        }
        return masks;
    }

    private void capture(StepResult failed) {
        String at = failed == null ? null : failed.stepKey();
        boolean over = page == null || session.over();
        if (!over) {
            session.limit(Duration.ofSeconds(20));
        }
        if (options.trace() && over) {
            evidence.add(new Captured("TRACE_ZIP", at, null, null, "CAPTURE_FAILED"));
        } else if (options.trace()) {
            stopTracing(at);
        } else {
            evidence.add(new Captured("TRACE_ZIP", at, null, null, "CAPTURE_DISABLED"));
        }
        if (over) {
            evidence.add(new Captured("SCREENSHOT", at, null, null, options.screenshots() ? "CAPTURE_FAILED" : "CAPTURE_DISABLED"));
        } else if (options.screenshots()) {
            picture(at, failed == null);
        } else {
            evidence.add(new Captured("SCREENSHOT", at, null, null, "CAPTURE_DISABLED"));
        }
        if (options.summary()) {
            String text = console.isEmpty() ? "No console messages.\n" : String.join("\n", console) + "\n";
            evidence.add(new Captured("CONSOLE_LOG", null, "text/plain", text.getBytes(StandardCharsets.UTF_8), null));
            evidence.add(new Captured("NETWORK_SUMMARY", null, "application/json", JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(network), null));
        } else {
            evidence.add(new Captured("CONSOLE_LOG", null, null, null, "CAPTURE_DISABLED"));
            evidence.add(new Captured("NETWORK_SUMMARY", null, null, null, "CAPTURE_DISABLED"));
        }
        if (!over) {
            session.end(page);
        }
    }
}
