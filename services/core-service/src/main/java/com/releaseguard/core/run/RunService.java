package com.releaseguard.core.run;

import com.releaseguard.core.audit.AuditService;
import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.auth.Role;
import com.releaseguard.core.common.ApiException;
import com.releaseguard.core.common.Checks;
import com.releaseguard.core.common.CorrelationIdFilter;
import com.releaseguard.core.environment.EnvironmentName;
import com.releaseguard.core.environment.EnvironmentService;
import com.releaseguard.core.environment.EnvironmentService.Target;
import com.releaseguard.core.messaging.Outbox;
import com.releaseguard.core.messaging.Topics;
import com.releaseguard.core.project.Project;
import com.releaseguard.core.project.Projects;
import com.releaseguard.core.run.Runs.Filter;
import com.releaseguard.core.run.Runs.Row;
import com.releaseguard.core.run.Runs.Settings;
import com.releaseguard.core.testcase.TestCaseService;
import com.releaseguard.core.testcase.TestCaseService.Runnable;
import com.releaseguard.core.workspace.WorkspaceService;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;

@Service
public class RunService {

    enum Trigger { MANUAL, RERUN, REGRESSION }

    enum Status { QUEUED, RUNNING, PASSED, FAILED, ERROR, TIMED_OUT, CANCELLED }

    record Input(UUID projectId, UUID environmentId, List<UUID> testCaseVersionIds, String browser, String executionMode, Integer retryCount, Integer stepTimeoutSeconds,
                 Integer overallTimeoutSeconds, Boolean captureScreenshots, Boolean captureTrace, Boolean captureConsoleNetworkSummary, String runNote) {
    }

    public record Accepted(UUID runId, String displayKey, String status, Instant createdAt, String detailsUrl, String eventsUrl) {
    }

    record Detail(Row summary, Settings settings, String runNote, String buildLabel, int environmentVersion, String workerVersion, String notice, List<Runs.CaseRow> cases,
                  Map<String, Object> reasons) {
    }

    record RunState(UUID id, String displayKey, String status) {
    }

    record Result(Runs.CaseRow result, RunState run, List<Runs.Attempt> attempts, Classifications.Classification classification,
                  List<Runs.Follow> investigations, List<Runs.Follow> bugs) {
    }

    record Page(List<Row> items, int page, int size, long totalItems, int totalPages, Map<String, Integer> counts, List<Runs.Person> people) {
    }

    record Query(String q, String status, UUID projectId, String environment, UUID startedBy, String trigger, String from, String to) {
    }

    private static final int LARGEST_EVENT = 256 * 1024;
    static final int EXPORT_LIMIT = 10_000;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Runs runs;
    private final RunTracker tracker;
    private final RunFeed feed;
    private final Classifications classifications;
    private final Projects projects;
    private final EnvironmentService environments;
    private final TestCaseService tests;
    private final WorkspaceService workspaces;
    private final Outbox outbox;
    private final AuditService audit;

    RunService(Runs runs, RunTracker tracker, RunFeed feed, Classifications classifications, Projects projects, EnvironmentService environments, TestCaseService tests, WorkspaceService workspaces, Outbox outbox,
               AuditService audit) {
        this.runs = runs;
        this.tracker = tracker;
        this.feed = feed;
        this.classifications = classifications;
        this.projects = projects;
        this.environments = environments;
        this.tests = tests;
        this.workspaces = workspaces;
        this.outbox = outbox;
        this.audit = audit;
    }

    private static void requireTester(CurrentUser user) {
        user.require(Role.ADMIN, Role.QA_LEAD, Role.QA_ENGINEER, Role.DEVELOPER);
    }

    private Row find(CurrentUser user, UUID id) {
        return runs.find(user.workspaceId(), id).orElseThrow(ApiException::notFound);
    }

    @Transactional
    Accepted start(CurrentUser user, String key, Input input) {
        requireTester(user);
        String hash = sha(JSON.writeValueAsString(input));
        var existing = existing(user, key, hash);
        if (existing != null) {
            return existing;
        }
        Checks checks = new Checks();
        if (input.projectId() == null) {
            checks.reject("projectId", "REQUIRED", "Choose a project.");
        }
        if (input.environmentId() == null) {
            checks.reject("environmentId", "REQUIRED", "Choose an environment.");
        }
        List<UUID> versions = input.testCaseVersionIds();
        checkChoice(checks, versions);
        if (input.browser() != null && !input.browser().equals("CHROMIUM")) {
            checks.reject("browser", "INVALID_VALUE", "Only Chromium is supported.");
        }
        if (input.executionMode() != null && !input.executionMode().equals("SEQUENTIAL")) {
            checks.reject("executionMode", "INVALID_VALUE", "Tests run one after another.");
        }
        var defaults = workspaces.view(user);
        Settings settings = new Settings("CHROMIUM", "SEQUENTIAL", checks.number("retryCount", input.retryCount() == null ? 1 : input.retryCount(), 0, 2),
                checks.number("stepTimeoutSeconds", input.stepTimeoutSeconds() == null ? defaults.stepTimeoutSeconds() : input.stepTimeoutSeconds(), 1, 60),
                checks.number("overallTimeoutSeconds", input.overallTimeoutSeconds() == null ? defaults.runTimeoutMinutes() * 60 : input.overallTimeoutSeconds(), 60, 1800),
                !Boolean.FALSE.equals(input.captureScreenshots()), !Boolean.FALSE.equals(input.captureTrace()), !Boolean.FALSE.equals(input.captureConsoleNetworkSummary()));
        String note = checks.text("runNote", input.runNote(), 0, 500);
        checks.done();
        return create(user, key, hash, input.projectId(), input.environmentId(), versions, settings, note, Trigger.MANUAL, null, null);
    }

    public static void checkChoice(Checks checks, List<UUID> versions) {
        if (versions == null || versions.isEmpty() || versions.size() > 50 || versions.stream().anyMatch(java.util.Objects::isNull) || new HashSet<>(versions).size() != versions.size()) {
            checks.reject("testCaseVersionIds", "INVALID_VALUE", "Choose 1 to 50 different approved tests.");
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Accepted repeated(CurrentUser user, String key, Object request) {
        requireTester(user);
        return existing(user, key, sha(JSON.writeValueAsString(request)));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Accepted startRegression(CurrentUser user, String key, Object request, UUID projectId, UUID environmentId, List<UUID> versions, int retryCount, String note, String sourceKey) {
        requireTester(user);
        var defaults = workspaces.view(user);
        return create(user, key, sha(JSON.writeValueAsString(request)), projectId, environmentId, versions, new Settings("CHROMIUM", "SEQUENTIAL", retryCount, defaults.stepTimeoutSeconds(),
                defaults.runTimeoutMinutes() * 60, true, true, true), note, Trigger.REGRESSION, null, sourceKey);
    }

    private Accepted existing(CurrentUser user, String key, String hash) {
        if (key == null || key.length() < 8 || key.length() > 128 || !key.chars().allMatch(c -> c > 0x20 && c < 0x7f)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED", "Send an Idempotency-Key header with 8 to 128 characters.");
        }
        var found = runs.existing(user.workspaceId(), user.id(), key).orElse(null);
        if (found == null) {
            return null;
        }
        if (!found.requestHash().equals(hash)) {
            throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED", "This key was already used for a different test run.");
        }
        return accepted(find(user, found.id()));
    }

    private static Accepted accepted(Row row) {
        String url = "/api/v1/test-runs/" + row.id();
        return new Accepted(row.id(), row.displayKey(), row.status(), row.queuedAt(), url, url + "/events");
    }

    private Accepted create(CurrentUser user, String key, String hash, UUID projectId, UUID environmentId, List<UUID> versions, Settings settings, String note, Trigger trigger, Row rerunOf,
                            String sourceKey) {
        Project project = projects.getWritable(user, projectId);
        Target target = environments.runnableTarget(user, environmentId);
        if (!target.projectId().equals(project.id())) {
            throw ApiException.notFound();
        }
        List<Runnable> chosen = tests.runnable(user, target, versions);
        UUID id = UUID.randomUUID();
        UUID execution = UUID.randomUUID();
        Map<String, Object> snapshot = target.contract();
        runs.add(id, execution, user.workspaceId(), project.id(), project.projectKey(), target.id(), snapshot, settings, note, trigger.name(), rerunOf == null ? null : rerunOf.id(), user.id(), key, hash,
                UUID.fromString(MDC.get(CorrelationIdFilter.KEY)), chosen);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("runId", id.toString());
        payload.put("executionId", execution.toString());
        payload.put("projectId", project.id().toString());
        payload.put("environment", snapshot);
        payload.put("browser", settings.browser());
        payload.put("executionMode", settings.executionMode());
        payload.put("retryCount", settings.retryCount());
        payload.put("stepTimeoutSeconds", settings.stepTimeoutSeconds());
        payload.put("overallTimeoutSeconds", settings.overallTimeoutSeconds());
        payload.put("captureScreenshots", settings.captureScreenshots());
        payload.put("captureTrace", settings.captureTrace());
        payload.put("captureConsoleNetworkSummary", settings.captureConsoleNetworkSummary());
        payload.put("testCases", chosen.stream().map(t -> Map.of("testCaseId", t.testCaseId().toString(), "testCaseVersionId", t.versionId().toString(), "planSchemaVersion", 1,
                "plan", t.plan(), "contentHash", t.contentHash(), "approval", Map.of("approvedBy", t.approvedBy().toString(), "approvedAt", t.approvedAt().toString()))).toList());
        if (outbox.add(user, Topics.EXECUTION_RUN_REQUESTED, "TEST_RUN", id, payload) > LARGEST_EVENT) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "RUN_TOO_LARGE", "These tests are too large for one run. Choose fewer.");
        }
        Row saved = find(user, id);
        Map<String, Object> described = new LinkedHashMap<>(Map.of("run", saved.displayKey(), "environment", saved.environment().name(), "tests",
                chosen.stream().map(Runnable::displayKey).toList()));
        if (rerunOf != null) {
            described.put("rerunOf", rerunOf.displayKey());
        }
        if (sourceKey != null) {
            described.put("regressionFor", sourceKey);
        }
        audit.record(user, project.id(), "TEST_RUN", id, switch (trigger) {
            case MANUAL -> "TEST_RUN_REQUESTED";
            case RERUN -> "TEST_RUN_REPEATED";
            case REGRESSION -> "REGRESSION_RUN_REQUESTED";
        }, null, described);
        return accepted(saved);
    }

    @Transactional
    Accepted rerun(CurrentUser user, UUID id, String key) {
        requireTester(user);
        Row old = find(user, id);
        String hash = "rerun-" + id;
        var existing = existing(user, key, hash);
        if (existing != null) {
            return existing;
        }
        if (old.completedAt() == null) {
            throw ApiException.conflict("INVALID_TRANSITION", "This run has not ended yet.");
        }
        var more = runs.more(id);
        return create(user, key, hash, old.project().id(), old.environment().id(), runs.cases(user.workspaceId(), id).stream().map(Runs.CaseRow::testCaseVersionId).toList(),
                more.settings(), more.runNote(), Trigger.RERUN, old, null);
    }

    @Transactional
    Detail cancel(CurrentUser user, UUID id) {
        requireTester(user);
        var run = runs.lock(user.workspaceId(), id).orElseThrow(ApiException::notFound);
        if (run.ended()) {
            throw ApiException.conflict("INVALID_TRANSITION", "This run has already ended.");
        }
        if (!run.cancelRequested()) {
            tracker.cancel(run, user);
            audit.record(user, run.projectId(), "TEST_RUN", id, "TEST_RUN_CANCELLED", Map.of("status", run.status()), Map.of("run", run.displayKey()));
        }
        return view(user, id);
    }

    @Transactional(readOnly = true)
    Detail view(CurrentUser user, UUID id) {
        Row row = find(user, id);
        var more = runs.more(id);
        String notice = !row.status().equals("QUEUED") ? null : more.unsent() ? "MESSAGING_UNAVAILABLE"
                : row.queuedAt().isBefore(Instant.now().minus(Duration.ofSeconds(30))) ? "WAITING_FOR_WORKER" : null;
        return new Detail(row, more.settings(), more.runNote(), more.buildLabel(), more.environmentVersion(), more.workerVersion(), notice, runs.cases(user.workspaceId(), id), runs.reasons(id));
    }

    @Transactional(readOnly = true)
    SseEmitter events(CurrentUser user, UUID id) {
        Row row = find(user, id);
        return feed.open(id, row.status(), row.completedAt() != null);
    }

    @Transactional(readOnly = true)
    Result result(CurrentUser user, UUID id) {
        var result = runs.result(user.workspaceId(), id).orElseThrow(ApiException::notFound);
        Row run = find(user, runs.runOf(id));
        return new Result(result, new RunState(run.id(), run.displayKey(), run.status()), runs.attempts(user.workspaceId(), id), classifications.find(id).orElse(null), runs.investigations(id), runs.bugs(id));
    }

    @Transactional
    Classifications.Classification classify(CurrentUser user, UUID id) {
        requireTester(user);
        var result = runs.result(user.workspaceId(), id).orElseThrow(ApiException::notFound);
        Row run = find(user, runs.runOf(id));
        if (run.completedAt() == null) {
            throw ApiException.conflict("INVALID_TRANSITION", "This run has not ended yet.");
        }
        var before = classifications.find(id).orElse(null);
        if (!classifications.again(user, id)) {
            throw before != null ? ApiException.conflict("INVALID_TRANSITION", "This failure is already classified, or the answer is still expected.")
                    : ApiException.conflict("NOTHING_TO_CLASSIFY", "This result has no recorded failure to classify.");
        }
        audit.record(user, run.project().id(), "TEST_RUN", run.id(), "CLASSIFICATION_REQUESTED", null, Map.of("test", result.displayKey()));
        return classifications.find(id).orElseThrow();
    }

    @Transactional(readOnly = true)
    List<Runs.StepRow> steps(CurrentUser user, UUID id) {
        return runs.steps(runs.result(user.workspaceId(), id).orElseThrow(ApiException::notFound).resultId());
    }

    private Filter filter(CurrentUser user, Checks checks, Query f) {
        ZoneId zone = ZoneId.of(workspaces.view(user).timezone());
        String q = f.q() == null || f.q().isBlank() ? null : checks.text("q", f.q(), 0, 200);
        Status status = f.status() == null || f.status().isBlank() ? null : checks.choice("status", f.status(), Status.class);
        EnvironmentName environment = f.environment() == null || f.environment().isBlank() ? null : checks.choice("environment", f.environment(), EnvironmentName.class);
        Trigger trigger = f.trigger() == null || f.trigger().isBlank() ? null : checks.choice("trigger", f.trigger(), Trigger.class);
        LocalDate from = checks.day("from", f.from());
        LocalDate to = checks.day("to", f.to());
        return new Filter(q, status == null ? null : status.name(), f.projectId(), environment == null ? null : environment.name(), f.startedBy(), trigger == null ? null : trigger.name(),
                from == null ? null : from.atStartOfDay(zone).toInstant(), to == null ? null : to.plusDays(1).atStartOfDay(zone).toInstant());
    }

    @Transactional(readOnly = true)
    Page list(CurrentUser user, Query query, Integer page, Integer size) {
        Checks checks = new Checks();
        int p = checks.number("page", page == null ? 0 : page, 0, 1_000_000);
        int s = checks.number("size", size == null ? 20 : size, 1, 100);
        Filter filter = filter(user, checks, query);
        checks.done();
        var counts = runs.counts(user.workspaceId(), filter);
        long total = filter.status() == null ? counts.values().stream().mapToLong(n -> n).sum() : counts.getOrDefault(filter.status(), 0);
        return new Page(runs.list(user.workspaceId(), filter, s, (long) p * s), p, s, total, (int) ((total + s - 1) / s), counts, runs.people(user.workspaceId()));
    }

    @Transactional(readOnly = true)
    public List<Row> recent(CurrentUser user, UUID projectId, String environment, Instant from, Instant to, int most) {
        return runs.list(user.workspaceId(), new Filter(null, null, projectId, environment, null, null, from, to), most, 0);
    }

    @Transactional(readOnly = true)
    String export(CurrentUser user, Query query) {
        Checks checks = new Checks();
        Filter filter = filter(user, checks, query);
        checks.done();
        StringBuilder csv = new StringBuilder("\uFEFFRun ID,Project,Environment,Cases,Passed,Failed,Error,Timed out,Skipped,Cancelled,Status,Reason,Duration (s),Started by,Queued at,Started at,Ended at\r\n");
        for (Row r : runs.list(user.workspaceId(), filter, EXPORT_LIMIT, 0)) {
            var c = r.counts();
            for (Object value : new Object[] {r.displayKey(), r.project().name(), r.environment().name(), c.total(), c.passed(), c.failed(), c.error(), c.timedOut(), c.skipped(), c.cancelled(),
                    r.status(), r.errorCode(), r.durationMs() == null ? null : "%.1f".formatted(r.durationMs() / 1000.0), r.startedBy().displayName(), r.queuedAt(), r.startedAt()}) {
                csv.append(cell(value)).append(',');
            }
            csv.append(cell(r.completedAt())).append("\r\n");
        }
        return csv.toString();
    }

    // Shreshth :: A spreadsheet would run text that begins like a formula, so it gets an apostrophe.
    static String cell(Object value) {
        String text = value == null ? "" : value.toString();
        if (!text.isEmpty() && "=+-@\t\r".indexOf(text.charAt(0)) >= 0) {
            text = "'" + text;
        }
        return text.matches("(?s).*[\",\\r\\n].*") ? "\"" + text.replace("\"", "\"\"") + "\"" : text;
    }

    private static String sha(String text) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
