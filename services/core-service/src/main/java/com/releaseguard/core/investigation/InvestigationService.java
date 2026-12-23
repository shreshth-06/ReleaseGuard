package com.releaseguard.core.investigation;

import com.releaseguard.core.ai.InvestigationPromptAssembler;
import com.releaseguard.core.ai.LlmGateway;
import com.releaseguard.core.ai.LlmSettings;
import com.releaseguard.core.audit.AuditService;
import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.auth.Role;
import com.releaseguard.core.common.ApiException;
import com.releaseguard.core.common.Checks;
import com.releaseguard.core.common.CorrelationIdFilter;
import com.releaseguard.core.common.Paging;
import com.releaseguard.core.investigation.Investigations.Filter;
import com.releaseguard.core.investigation.Investigations.More;
import com.releaseguard.core.investigation.Investigations.Row;
import com.releaseguard.core.investigation.Investigations.Status;
import com.releaseguard.core.investigation.Investigations.Task;
import com.releaseguard.core.project.Projects;
import com.releaseguard.core.run.FailedResults;
import com.releaseguard.core.workspace.WorkspaceService;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@Service
public class InvestigationService {

    enum Category { APPLICATION_BUG, TEST_SCRIPT_ERROR, ENVIRONMENT_FAILURE, NETWORK_FAILURE, UNKNOWN }

    record Query(String q, String status, String category, UUID projectId, UUID resultId, String from, String to, BigDecimal minScore, BigDecimal maxScore) {
    }

    record Page(List<Row> items, int page, int size, long totalItems, int totalPages, Map<String, Integer> counts) {
    }

    record Recorded(String resultStatus, int attempts, String failureSummary, String environment, String browser) {
    }

    record Detail(Row summary, Recorded recorded, Investigations.Use use, List<Item> evidence, JsonNode analysis, Investigations.Ref bug) {
    }

    record Review(Long version, Boolean causeConfirmed, String category, String conclusion) {
    }

    record Dismissal(Long version, String reason) {
    }

    private final Investigations investigations;
    private final FailedResults results;
    private final Projects projects;
    private final WorkspaceService workspaces;
    private final LlmGateway ai;
    private final LlmSettings settings;
    private final AuditService audit;
    private final MeterRegistry metrics;

    InvestigationService(Investigations investigations, FailedResults results, Projects projects, WorkspaceService workspaces, LlmGateway ai, LlmSettings settings, AuditService audit, MeterRegistry metrics) {
        this.investigations = investigations;
        this.results = results;
        this.projects = projects;
        this.workspaces = workspaces;
        this.ai = ai;
        this.settings = settings;
        this.audit = audit;
        this.metrics = metrics;
    }

    private static void requireReviewer(CurrentUser user) {
        user.require(Role.ADMIN, Role.QA_LEAD, Role.QA_ENGINEER, Role.DEVELOPER);
    }

    private static UUID correlation() {
        return UUID.fromString(MDC.get(CorrelationIdFilter.KEY));
    }

    private static ApiException invalid(String message) {
        return ApiException.conflict("INVALID_TRANSITION", message);
    }

    private void withinLimits(CurrentUser user) {
        long[] recent = investigations.recent(user.workspaceId(), user.id());
        if (recent[0] >= settings.userHourlyLimit() || recent[1] >= settings.workspaceDailyLimit()) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "INVESTIGATION_LIMIT", recent[0] >= settings.userHourlyLimit()
                    ? "You can ask for " + settings.userHourlyLimit() + " investigations per hour. Try again later."
                    : "This workspace can ask for " + settings.workspaceDailyLimit() + " investigations per day. Try again tomorrow.");
        }
    }

    @Transactional
    Row start(CurrentUser user, UUID resultId) {
        requireReviewer(user);
        var result = results.find(user.workspaceId(), resultId).orElseThrow(ApiException::notFound);
        var project = projects.getWritable(user, result.projectId());
        if (!result.runEnded()) {
            throw invalid("This run has not ended yet.");
        }
        if (!result.failed()) {
            throw ApiException.conflict("NOTHING_TO_INVESTIGATE", "Only a result that failed, timed out or ended with an error can be investigated.");
        }
        withinLimits(user);
        UUID id = UUID.randomUUID();
        try {
            investigations.add(id, user.workspaceId(), project.id(), project.projectKey(), resultId, Math.max(1, result.attemptCount()), ai, InvestigationPromptAssembler.VERSION, user.id(), correlation());
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("ALREADY_INVESTIGATED", "This result already has an open investigation. Review, dismiss or retry that one.");
        }
        Row made = find(user, id);
        audit.record(user, project.id(), "INVESTIGATION", id, "INVESTIGATION_REQUESTED", null,
                Map.of("investigation", made.displayKey(), "run", made.run().displayKey(), "test", made.test().displayKey(), "provider", ai.provider(), "simulated", ai.simulated()));
        return made;
    }

    @Transactional
    Row retry(CurrentUser user, UUID id) {
        requireReviewer(user);
        Row row = lock(user, id);
        if (!row.status().equals(Status.FAILED.name())) {
            throw invalid("Only a failed investigation can be tried again.");
        }
        withinLimits(user);
        investigations.retry(id, user.workspaceId(), ai, InvestigationPromptAssembler.VERSION, user.id(), correlation());
        audit.record(user, row.project().id(), "INVESTIGATION", id, "INVESTIGATION_RETRIED", null, Map.of("investigation", row.displayKey(), "after", row.errorCode()));
        return find(user, id);
    }

    private Row find(CurrentUser user, UUID id) {
        return investigations.find(user.workspaceId(), id).orElseThrow(ApiException::notFound);
    }

    private Row lock(CurrentUser user, UUID id) {
        Row row = investigations.lock(user.workspaceId(), id).orElseThrow(ApiException::notFound);
        projects.getWritable(user, row.project().id());
        return row;
    }

    @Transactional(readOnly = true)
    Detail view(CurrentUser user, UUID id) {
        Row row = find(user, id);
        More more = investigations.more(id);
        var result = results.find(user.workspaceId(), row.resultId()).orElseThrow();
        return new Detail(row, new Recorded(result.status(), result.attemptCount(), result.failureSummary(), result.environment(), result.browser()), more.use(), more.evidence(), more.analysis(), more.bug());
    }

    @Transactional(readOnly = true)
    Page list(CurrentUser user, Query query, Integer page, Integer size) {
        Checks checks = new Checks();
        var window = Paging.Window.of(checks, page, size);
        ZoneId zone = ZoneId.of(workspaces.view(user).timezone());
        String q = query.q() == null || query.q().isBlank() ? null : checks.text("q", query.q(), 0, 200);
        Status status = query.status() == null || query.status().isBlank() ? null : checks.choice("status", query.status(), Status.class);
        Category category = query.category() == null || query.category().isBlank() ? null : checks.choice("category", query.category(), Category.class);
        var from = checks.day("from", query.from());
        var to = checks.day("to", query.to());
        score(checks, "minScore", query.minScore());
        score(checks, "maxScore", query.maxScore());
        checks.done();
        Filter filter = new Filter(q, status == null ? null : status.name(), category == null ? null : category.name(), query.projectId(), query.resultId(),
                from == null ? null : from.atStartOfDay(zone).toInstant(), to == null ? null : to.plusDays(1).atStartOfDay(zone).toInstant(), query.minScore(), query.maxScore());
        long total = investigations.count(user.workspaceId(), filter);
        return new Page(investigations.list(user.workspaceId(), filter, window), window.page(), window.size(), total, window.pages(total), investigations.counts(user.workspaceId(), filter));
    }

    private static void score(Checks checks, String field, BigDecimal value) {
        if (value != null && (value.signum() < 0 || value.compareTo(BigDecimal.ONE) > 0)) {
            checks.reject(field, "OUT_OF_RANGE", "Use a number from 0 to 1.");
        }
    }

    @Transactional
    Detail review(CurrentUser user, UUID id, Review input) {
        requireReviewer(user);
        Checks checks = new Checks();
        checks.version(input.version());
        boolean confirmed = Boolean.TRUE.equals(input.causeConfirmed());
        if (input.causeConfirmed() == null) {
            checks.reject("causeConfirmed", "REQUIRED", "Say whether the cause is confirmed.");
        }
        Category category = !confirmed ? null : checks.choice("category", input.category(), Category.class);
        if (category == Category.UNKNOWN) {
            checks.reject("category", "INVALID_VALUE", "A confirmed cause needs a category. Choose one, or leave the cause unconfirmed.");
        }
        if (!confirmed && input.category() != null) {
            checks.reject("category", "INVALID_VALUE", "Only a confirmed cause has a category.");
        }
        String conclusion = checks.text("conclusion", input.conclusion(), confirmed ? 10 : 0, 2000);
        checks.done();
        Row row = open(user, id, input.version(), List.of(Status.READY_FOR_REVIEW));
        investigations.reviewed(id, user.id(), confirmed, category == null ? null : category.name(), conclusion.isEmpty() ? null : conclusion);
        Map<String, Object> after = new HashMap<>(Map.of("investigation", row.displayKey(), "status", "REVIEWED", "causeConfirmed", confirmed));
        if (confirmed) {
            after.put("category", category.name());
        }
        audit.record(user, row.project().id(), "INVESTIGATION", id, "INVESTIGATION_REVIEWED", Map.of("status", row.status()), after);
        metrics.counter("rg.investigations", "outcome", "reviewed").increment();
        return view(user, id);
    }

    @Transactional
    Detail dismiss(CurrentUser user, UUID id, Dismissal input) {
        requireReviewer(user);
        Checks checks = new Checks();
        checks.version(input.version());
        String reason = checks.text("reason", input.reason(), 10, 500);
        checks.done();
        Row row = open(user, id, input.version(), List.of(Status.READY_FOR_REVIEW, Status.FAILED));
        investigations.dismissed(id, user.id(), reason);
        audit.record(user, row.project().id(), "INVESTIGATION", id, "INVESTIGATION_DISMISSED", Map.of("status", row.status()), Map.of("investigation", row.displayKey(), "status", "DISMISSED", "reason", reason));
        metrics.counter("rg.investigations", "outcome", "dismissed").increment();
        return view(user, id);
    }

    private Row open(CurrentUser user, UUID id, long version, List<Status> allowed) {
        Row row = lock(user, id);
        if (allowed.stream().noneMatch(s -> s.name().equals(row.status()))) {
            throw invalid(row.decision() != null ? "This investigation has already been decided." : "This investigation is not ready for a decision.");
        }
        if (row.version() != version) {
            throw ApiException.stale();
        }
        return row;
    }

    @Transactional
    public void finish(CurrentUser requester, Task task, JsonNode analysis, String error) {
        boolean changed = analysis != null ? investigations.ready(task.id(), analysis) : investigations.failed(task.id(), error);
        if (!changed) {
            return;
        }
        Row row = find(requester, task.id());
        audit.record(requester, task.projectId(), "INVESTIGATION", task.id(), analysis != null ? "INVESTIGATION_READY" : "INVESTIGATION_FAILED", null, analysis != null
                ? Map.of("investigation", row.displayKey(), "outcome", row.outcome(), "simulated", row.simulated()) : Map.of("investigation", row.displayKey(), "reason", error));
        metrics.counter("rg.investigations", "outcome", analysis == null ? "failed" : row.outcome().toLowerCase(java.util.Locale.ROOT)).increment();
    }

    public record Reviewed(UUID id, UUID resultId) {
    }

    @Transactional
    public Reviewed forBug(CurrentUser user, UUID id) {
        requireReviewer(user);
        Row row = lock(user, id);
        if (!row.status().equals(Status.REVIEWED.name())) {
            throw ApiException.conflict("REVIEW_REQUIRED", "A person has to review this investigation before it can become a bug report.");
        }
        return new Reviewed(id, row.resultId());
    }
}
