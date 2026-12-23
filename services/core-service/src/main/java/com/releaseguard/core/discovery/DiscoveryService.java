package com.releaseguard.core.discovery;

import com.releaseguard.core.audit.AuditService;
import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.auth.Role;
import com.releaseguard.core.common.ApiException;
import com.releaseguard.core.common.Checks;
import com.releaseguard.core.common.Paging;
import com.releaseguard.core.environment.EnvironmentService;
import com.releaseguard.core.environment.EnvironmentService.Target;
import com.releaseguard.core.worker.WorkerTask;
import com.releaseguard.core.worker.WorkerTasks;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@Service
public class DiscoveryService {

    public record View(Discoveries.Summary summary, boolean outdated, List<Discoveries.PageRow> pages) {
    }

    private static final Duration CHECK_PATIENCE = Duration.ofMinutes(5);
    private static final Duration DISCOVERY_PATIENCE = Duration.ofMinutes(10);
    private static final Logger log = LoggerFactory.getLogger(DiscoveryService.class);

    private final Discoveries discoveries;
    private final JourneyService journeys;
    private final EnvironmentService environments;
    private final WorkerTasks tasks;
    private final AuditService audit;

    DiscoveryService(Discoveries discoveries, JourneyService journeys, EnvironmentService environments,
                     WorkerTasks tasks, AuditService audit) {
        this.discoveries = discoveries;
        this.journeys = journeys;
        this.environments = environments;
        this.tasks = tasks;
        this.audit = audit;
    }

    private static void requireEnabled(Target target) {
        if (target.disabled()) {
            throw ApiException.conflict("ENVIRONMENT_DISABLED", "This environment is disabled. Make it active first.");
        }
    }

    @Transactional
    public WorkerTask checkConnection(CurrentUser user, UUID environmentId) {
        user.require(Role.ADMIN, Role.QA_LEAD);
        Target target = environments.writableTarget(user, environmentId);
        requireEnabled(target);
        return startCheck(user, target);
    }

    @Transactional
    public List<WorkerTask> checkProject(CurrentUser user, UUID projectId) {
        user.require(Role.ADMIN, Role.QA_LEAD);
        var targets = environments.writableTargets(user, projectId).stream().filter(t -> !t.disabled()).toList();
        if (targets.isEmpty()) {
            throw ApiException.conflict("ENVIRONMENT_DISABLED", "This project has no active environment to check.");
        }
        return targets.stream().map(t -> startCheck(user, t)).toList();
    }

    private WorkerTask startCheck(CurrentUser user, Target target) {
        return tasks.start(user, "CONNECTION_CHECK", target.id(), target.configurationVersion(), CHECK_PATIENCE,
                Map.of("environment", target.contract()));
    }

    @Transactional
    public View start(CurrentUser user, UUID environmentId) {
        user.require(Role.ADMIN, Role.QA_LEAD, Role.QA_ENGINEER);
        Target target = environments.writableTarget(user, environmentId);
        requireEnabled(target);
        UUID snapshot = UUID.randomUUID();
        var approved = journeys.approved(environmentId);
        Map<String, Object> payload = new HashMap<>(Map.of("environment", target.contract(), "snapshotId", snapshot.toString(),
                "journeys", approved));
        var task = tasks.start(user, "DISCOVERY", target.id(), target.configurationVersion(), DISCOVERY_PATIENCE, payload);
        discoveries.create(snapshot, task.id(), target.routes().size() + approved.size());
        audit.record(user, target.projectId(), "ENVIRONMENT", target.id(), "DISCOVERY_STARTED", null,
                Map.of("pages", target.routes().size() + approved.size()));
        return view(user, snapshot);
    }

    @Transactional(readOnly = true)
    public List<View> list(CurrentUser user, UUID environmentId) {
        Target target = environments.target(user, environmentId);
        return discoveries.ofEnvironment(user.workspaceId(), environmentId).stream()
                .map(s -> new View(s, s.environmentVersion() != target.configurationVersion(), List.of())).toList();
    }

    @Transactional(readOnly = true)
    public View view(CurrentUser user, UUID id) {
        var summary = discoveries.find(user.workspaceId(), id).orElseThrow(ApiException::notFound);
        Target target = environments.target(user, summary.environmentId());
        return new View(summary, summary.environmentVersion() != target.configurationVersion(), discoveries.pages(id));
    }

    @Transactional(readOnly = true)
    public Paging.Result<Discoveries.Element> elements(CurrentUser user, UUID id, String route, String stateKey,
                                                       String verification, String query, Integer page, Integer size) {
        discoveries.find(user.workspaceId(), id).orElseThrow(ApiException::notFound);
        Checks checks = new Checks();
        int p = checks.number("page", page == null ? 0 : page, 0, 100_000);
        int s = checks.number("size", size == null ? 20 : size, 1, 300);
        if (verification != null && !List.of("VERIFIED", "AMBIGUOUS", "UNVERIFIED").contains(verification)) {
            checks.reject("verification", "INVALID_VALUE", "Choose one of the listed values.");
        }
        checks.done();
        return discoveries.elements(id, route, stateKey, verification, query, p, s);
    }

    @Transactional
    public void received(UUID workspaceId, JsonNode payload) {
        UUID taskId = UUID.fromString(payload.get("taskId").asString());
        var open = tasks.lockOpen(taskId).filter(t -> t.workspaceId().equals(workspaceId)
                && t.type().equals(payload.get("type").asString())).orElse(null);
        if (open == null) {
            log.info("Result for task {} ignored: it is not waiting for one", taskId);
            return;
        }
        boolean succeeded = payload.get("status").asString().equals("SUCCEEDED");
        String code = payload.path("diagnosticCode").asString(null);
        String build = payload.path("buildLabel").asString(null);
        if (open.type().equals("CONNECTION_CHECK")) {
            String failure = succeeded ? null : code == null ? "UNKNOWN" : code;
            tasks.finish(taskId, succeeded, failure, build);
            environments.checked(open.requester(), open.environmentId(), open.environmentVersion(), failure);
            return;
        }
        var snapshot = discoveries.ofTask(taskId);
        JsonNode route = payload.get("route");
        if (route == null) {
            discoveries.finish(snapshot.id(), false);
            tasks.finish(taskId, false, code == null ? "UNKNOWN" : code, build);
            return;
        }
        if (!route.get("snapshotId").asString().equals(snapshot.id().toString()) || payload.get("partCount").asInt() != snapshot.partCount()
                || payload.get("part").asInt() > snapshot.partCount()) {
            log.warn("Result for task {} ignored: it belongs to another discovery", taskId);
            return;
        }
        store(open, snapshot.id(), payload.get("part").asInt(), route);
        tasks.progress(taskId, build, DISCOVERY_PATIENCE);
        if (discoveries.pages(snapshot.id()).size() == snapshot.partCount()) {
            boolean usable = discoveries.finish(snapshot.id(), true);
            tasks.finish(taskId, usable, usable ? null : "NO_PAGE_READ", build);
        }
    }

    private void store(WorkerTasks.Open open, UUID snapshot, int part, JsonNode page) {
        String route = page.get("route").asString();
        boolean failed = page.get("status").asString().equals("FAILED");
        String error = page.path("errorCode").asString(null);
        List<JsonNode> elements = new ArrayList<>();
        page.get("elements").forEach(elements::add);
        if (!failed && !environments.target(open.requester(), open.environmentId()).allowsPage(route)) {
            failed = true;
            error = "PAGE_NOT_ALLOWED";
        }
        discoveries.addPage(snapshot, part, route, page.get("stateKey").asString(), error, failed, failed ? List.of() : elements);
    }

    @Transactional
    public void endOverdue() {
        for (var open : tasks.lockOverdue()) {
            boolean usable = open.type().equals("DISCOVERY") && discoveries.finish(discoveries.ofTask(open.id()).id(), false);
            tasks.finish(open.id(), usable, "WORKER_NO_ANSWER", null);
            log.warn("{} {} ended: the Browser Worker did not answer", open.type(), open.id());
        }
    }
}
