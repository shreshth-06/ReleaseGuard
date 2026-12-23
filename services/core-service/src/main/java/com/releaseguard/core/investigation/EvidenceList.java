package com.releaseguard.core.investigation;

import com.releaseguard.core.aicall.LeakGuard;
import com.releaseguard.core.run.FailedResults;
import com.releaseguard.core.run.FailedResults.Result;
import com.releaseguard.core.run.FailedResults.Step;
import com.releaseguard.core.run.FailedResults.Try;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
class EvidenceList {

    static final int MOST_STEPS = 30;
    static final int MOST_LINES = 8;
    static final int MOST_REQUESTS = 10;
    private static final int MOST_CRITERIA = 10;
    private static final int MOST_FILES = 4;
    private static final int SLOW_MS = 3_000;
    static final String LEFT_OUT = "[Left out: it may hold a secret or internal details]";

    private static final Pattern LINE = Pattern.compile("^\\S+Z (error|page error|warning): (.*)$");
    private static final Pattern ADDRESS = Pattern.compile("(?i)\\b(?:https?|wss?)://[^/\\s\"'<>)]+");
    private static final Pattern QUERY = Pattern.compile("\\?[^\\s\"'<>)]*=[^\\s\"'<>)]*");
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+");
    private static final Pattern LONG_NUMBER = Pattern.compile("(?<![\\d.])\\d(?:[ -]?\\d){12,18}(?![\\d.])");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final FailedResults results;
    private final JdbcClient jdbc;
    private final LeakGuard guard;

    EvidenceList(FailedResults results, JdbcClient jdbc, LeakGuard guard) {
        this.results = results;
        this.jdbc = jdbc;
        this.guard = guard;
    }

    private record Story(String title, String description) {
    }

    private final class Numbered {
        final List<Item> items = new ArrayList<>();
        final Result of;

        Numbered(Result of) {
            this.of = of;
        }

        void add(String kind, String source, String text) {
            add(kind, source, text, null);
        }

        void add(String kind, String source, String text, UUID file) {
            items.add(new Item("E" + (items.size() + 1), kind, source, text, file));
        }

        String clean(String text, int longest) {
            return EvidenceList.clean(guard, text, longest, of.healthPath(), of.buildLabel());
        }
    }

    static String clean(LeakGuard guard, String text, int longest, String healthPath, String buildLabel) {
        if (text == null) {
            return "";
        }
        if (guard.refuse(text, healthPath, buildLabel).isPresent()) {
            return LEFT_OUT;
        }
        String clean = ADDRESS.matcher(text).replaceAll("");
        clean = QUERY.matcher(clean).replaceAll("?[left out]");
        clean = EMAIL.matcher(clean).replaceAll("[email address]");
        clean = LONG_NUMBER.matcher(clean).replaceAll("[long number]").replaceAll("\\p{Cntrl}+", " ").strip();
        if (clean.length() <= longest) {
            return clean;
        }
        return clean.substring(0, Character.isHighSurrogate(clean.charAt(longest - 2)) ? longest - 2 : longest - 1) + "…";
    }

    private static String cut(String text, int longest) {
        return text.length() <= longest ? text : text.substring(0, longest - 1) + "…";
    }

    private static String seconds(Long millis) {
        return millis == null ? "an unknown time" : String.format(java.util.Locale.ROOT, "%.1f s", millis / 1000.0);
    }

    private static String named(String status) {
        return status.toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
    }

    List<Item> collect(UUID workspace, Result of) {
        Numbered list = new Numbered(of);
        List<Try> tries = results.tries(workspace, of.id());
        list.add("RESULT", "RELEASEGUARD", "The result of the test is %s after %d %s. Browser: %s. Time limit of one step: %d s.".formatted(of.status(), of.attemptCount(),
                of.attemptCount() == 1 ? "try" : "tries", named(of.browser()), of.stepTimeoutSeconds()));
        list.add("TEST", "PERSON", "The approved test: %s. Its objective: %s".formatted(of.title(), cut(of.objective(), 1000)));
        if (of.requirementVersionId() != null) {
            var story = jdbc.sql("SELECT title, description FROM requirement_versions WHERE id = ?").param(of.requirementVersionId()).query(Story.class).single();
            list.add("REQUIREMENT", "PERSON", story.title() + ". " + cut(story.description(), 2000));
            jdbc.sql("""
                    SELECT a.criterion_key || ': ' || a.description FROM test_case_criteria c JOIN acceptance_criteria a ON a.id = c.acceptance_criterion_id
                    WHERE c.test_case_version_id = ? ORDER BY a.sequence_no LIMIT ?""").params(of.testCaseVersionId(), MOST_CRITERIA).query(String.class).list()
                    .forEach(text -> list.add("CRITERION", "PERSON", text));
        }
        Try last = tries.isEmpty() ? null : tries.getLast();
        for (Try t : tries) {
            String message = t == last ? "" : " " + list.clean(t.message(), 400);
            list.add("TRY", "BROWSER", "Try %d ended as %s after %s.%s%s".formatted(t.number(), t.status(), seconds(t.durationMs()), t.errorType() == null ? "" : " Error: " + t.errorType() + ".", message));
        }
        if (last == null) {
            list.add("SIGNALS", "RELEASEGUARD", "No try was recorded, so there are no steps, logs or pictures.");
        } else {
            steps(list, of, last);
            signals(list, last);
            logs(list, workspace, last);
        }
        suggestion(list, of);
        var before = results.lastPass(of.id());
        list.add("COMPARISON", "RELEASEGUARD", before.map(b -> "This version of the test passed before in this environment. Since then the application build %s, and the settings of the environment %s."
                .formatted(b.sameBuild() == null ? "may have changed, because it is not known for both" : b.sameBuild() ? "is the same" : "has changed", b.sameSettings() ? "are the same" : "have changed"))
                .orElse("This version of the test has never passed before in this environment."));
        return list.items;
    }

    private void steps(Numbered list, Result of, Try last) {
        var steps = results.steps(of.id()).stream().filter(s -> s.attempt() == last.number()).toList();
        for (Step s : steps.subList(Math.max(0, steps.size() - MOST_STEPS), steps.size())) {
            StringBuilder text = new StringBuilder("%s %s%s: %s after %s.".formatted(s.key(), s.action(), s.locator() == null ? "" : " " + list.clean(s.locator(), 200), s.status(), seconds(s.durationMs())));
            if (s.errorType() != null) {
                text.append(" Error: ").append(s.errorType()).append('.');
            }
            for (var part : new String[][] {{"", s.message()}, {"Expected: ", s.expected()}, {"Observed: ", s.actual()}}) {
                if (part[1] != null && !part[1].isBlank()) {
                    text.append(' ').append(part[0]).append(list.clean(part[1], 400));
                }
            }
            list.add("STEP", "BROWSER", text.toString());
        }
    }

    private void signals(Numbered list, Try last) {
        if (last.signals() == null) {
            list.add("SIGNALS", "RELEASEGUARD", "The browser recorded no counts for the last try, because it ended early.");
            return;
        }
        var s = last.signals();
        String answers = s.get("httpStatusCounts") instanceof Map<?, ?> counts && !counts.isEmpty()
                ? counts.entrySet().stream().map(e -> e.getKey() + ": " + e.getValue()).sorted().reduce((a, b) -> a + ", " + b).orElseThrow() : "none";
        list.add("SIGNALS", "BROWSER", "Answers of the server by status: %s. Console errors: %s. A request failed on the network: %s. A time limit was reached: %s.%s".formatted(answers,
                s.getOrDefault("consoleErrorCount", "not known"), yes(s.get("networkFailure")), yes(s.get("timeout")),
                s.containsKey("locatorMatchCount") ? " Elements that matched the failing step: " + s.get("locatorMatchCount") + "." : ""));
    }

    private static String yes(Object value) {
        return value == null ? "not known" : Boolean.TRUE.equals(value) ? "yes" : "no";
    }

    private void logs(Numbered list, UUID workspace, Try last) {
        int files = 0;
        for (var file : last.files()) {
            boolean stored = file.state().equals("STORED");
            switch (file.type()) {
                case "CONSOLE_LOG" -> {
                    String log = stored ? results.log(workspace, file.id()).orElse(null) : null;
                    if (log == null) {
                        list.add("CONSOLE", "RELEASEGUARD", "The console log is not available" + reason(file.reasonCode()) + ".", stored ? file.id() : null);
                        break;
                    }
                    var lines = log.lines().map(LINE::matcher).filter(java.util.regex.Matcher::matches).map(m -> m.group(1) + ": " + list.clean(m.group(2), 300)).distinct().toList();
                    if (lines.isEmpty()) {
                        list.add("CONSOLE", "BROWSER", "The console log holds no errors and no warnings.", file.id());
                    }
                    lines.stream().limit(MOST_LINES).forEach(line -> list.add("CONSOLE", "BROWSER", line, file.id()));
                }
                case "NETWORK_SUMMARY" -> {
                    String log = stored ? results.log(workspace, file.id()).orElse(null) : null;
                    if (log == null || !network(list, file.id(), log)) {
                        list.add("NETWORK", "RELEASEGUARD", "The list of requests is not available" + reason(file.reasonCode()) + ".", stored ? file.id() : null);
                    }
                }
                default -> {
                    if (files < MOST_FILES) {
                        files++;
                        String what = (file.type().equals("SCREENSHOT") ? "screenshot" : "browser trace") + (file.stepKey() == null ? "" : " at step " + file.stepKey());
                        list.add("FILE", "RELEASEGUARD", stored ? "A " + what + " is stored for people to look at. Its content is not part of this evidence." : "There is no " + what + reason(file.reasonCode()) + ".",
                                stored ? file.id() : null);
                    }
                }
            }
        }
    }

    private static String reason(String code) {
        return code == null ? "" : ". Reason: " + code;
    }

    private boolean network(Numbered list, UUID file, String log) {
        JsonNode entries;
        try {
            entries = JSON.readTree(log);
        } catch (JacksonException e) {
            return false;
        }
        int all = 0;
        List<String> noticed = new ArrayList<>();
        for (JsonNode e : entries) {
            String path = e.path("path").asString("");
            if (path.equals(list.of.healthPath())) {
                continue;
            }
            all++;
            String outcome = e.path("outcome").asString(null);
            int status = e.path("status").asInt(0);
            int time = e.path("durationMs").asInt(0);
            if (outcome != null || status >= 400 || time >= SLOW_MS) {
                noticed.add("%s %s (%s)%s%s".formatted(e.path("method").asString(""), list.clean(path, 200), e.path("type").asString(""),
                        status == 0 ? "" : " answered " + status + " after " + seconds((long) time), outcome == null ? "" : " " + outcome));
            }
        }
        var lines = noticed.stream().distinct().toList();
        lines.stream().limit(MOST_REQUESTS).forEach(line -> list.add("NETWORK", "BROWSER", line, file));
        list.add("NETWORK", "BROWSER", "%d requests were recorded. %s failed, were refused with an error or took 3 s or longer.".formatted(all, noticed.isEmpty() ? "None" : String.valueOf(noticed.size())), file);
        return true;
    }

    private void suggestion(Numbered list, Result of) {
        var found = results.suggestion(of.id()).filter(s -> s.status().equals("COMPLETED")).orElse(null);
        if (found == null) {
            list.add("CLASSIFICATION", "MODEL", "No classification of this failure is available.");
            return;
        }
        list.add("CLASSIFICATION", "MODEL", found.category().equals("UNKNOWN") ? "The classification model gave no suggestion: the evidence was not clear enough for it."
                : "The classification model suggests %s with a score of %s. The score is not a probability. With new kinds of faults only about half of its suggestions were right."
                        .formatted(found.category(), found.score().setScale(2, java.math.RoundingMode.HALF_UP)));
        list.add("HISTORY", "RELEASEGUARD", !found.calculated() ? "Too little history: %d comparable runs of this test, at least 5 are needed.".formatted(found.comparableRuns())
                : "Of the latest %d comparable runs of this test %s passed and %s failed. Comparable means the same test version, application build, settings and browser. %s".formatted(found.comparableRuns(),
                        found.passes(), found.failures(), found.flaky() ? "So the test is called flaky." : "So the test is not called flaky."));
    }
}
