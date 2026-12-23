package com.releaseguard.core.environment;

import com.releaseguard.core.audit.AuditService;
import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.auth.Role;
import com.releaseguard.core.common.ApiException;
import com.releaseguard.core.common.Checks;
import com.releaseguard.core.project.Project;
import com.releaseguard.core.project.Projects;
import com.releaseguard.core.worker.WorkerTask;
import com.releaseguard.core.worker.WorkerTasks;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EnvironmentService {

    private static final Pattern REF_NAME = Pattern.compile("[A-Z][A-Z0-9_]{1,63}");
    private static final Pattern REF = Pattern.compile("env:RG_[A-Z0-9_]{1,60}");

    public record Input(String name, String baseUrl, List<String> allowedRoutePrefixes, String healthCheckPath,
                        String browser, Map<String, String> credentialRefs, String status, Long version) {
    }

    public record View(UUID id, UUID projectId, EnvironmentName name, String baseUrl, List<String> allowedRoutePrefixes,
                       String healthCheckPath, String browser, EnvironmentStatus status,
                       Map<String, String> credentialRefs, int configurationVersion, WorkerTask lastCheck,
                       Instant createdAt, Instant updatedAt, long version) {
        static View of(TargetEnvironment e, CurrentUser user, WorkerTask lastCheck) {
            boolean hidden = user.role() == Role.VIEWER;
            return new View(e.id, e.project.id(), e.name, hidden ? null : e.baseUrl, e.allowedRoutePrefixes,
                    e.healthCheckPath, e.browser, e.status, hidden ? null : e.credentialSecretRefs,
                    e.configurationVersion, lastCheck, e.createdAt, e.updatedAt, e.version);
        }
    }

    private final EnvironmentRepository environments;
    private final EnvironmentVersionRepository versions;
    private final Projects projects;
    private final TargetPolicy targets;
    private final AuditService audit;
    private final WorkerTasks tasks;

    EnvironmentService(EnvironmentRepository environments, EnvironmentVersionRepository versions, Projects projects,
                       TargetPolicy targets, AuditService audit, WorkerTasks tasks) {
        this.environments = environments;
        this.versions = versions;
        this.projects = projects;
        this.targets = targets;
        this.audit = audit;
        this.tasks = tasks;
    }

    private View viewOf(TargetEnvironment e, CurrentUser user) {
        return View.of(e, user, tasks.latestChecks(List.of(e.id)).get(e.id));
    }

    private List<View> viewsOf(List<TargetEnvironment> found, CurrentUser user) {
        var checks = tasks.latestChecks(found.stream().map(e -> e.id).toList());
        return found.stream().map(e -> View.of(e, user, checks.get(e.id))).toList();
    }

    public record Target(UUID id, UUID projectId, String name, boolean disabled, String baseUrl, List<String> routes,
                         String healthPath, Map<String, String> refs, int configurationVersion) {

        public Map<String, Object> contract() {
            Map<String, Object> map = new TreeMap<>(Map.of("environmentId", id.toString(), "configurationVersion",
                    configurationVersion, "baseUrl", baseUrl, "allowedRoutePrefixes", routes, "dataRefs", refs));
            if (healthPath != null) {
                map.put("healthCheckPath", healthPath);
            }
            return map;
        }

        public boolean allowsPage(String path) {
            String clean = trim(path);
            return !isHealth(clean) && routes.stream().map(Target::trim)
                    .anyMatch(p -> p.equals("/") || clean.equals(p) || clean.startsWith(p + "/"));
        }

        private boolean isHealth(String path) {
            if (healthPath == null) {
                return false;
            }
            String health = trim(healthPath).toLowerCase(Locale.ROOT);
            String lower = path.toLowerCase(Locale.ROOT);
            return lower.equals(health) || !health.equals("/") && lower.startsWith(health + "/");
        }

        private static String trim(String path) {
            return path.length() > 1 && path.endsWith("/") ? trim(path.substring(0, path.length() - 1)) : path;
        }
    }

    private static Target target(TargetEnvironment e) {
        return new Target(e.id, e.project.id(), e.name.name(), e.status == EnvironmentStatus.DISABLED, e.baseUrl,
                e.allowedRoutePrefixes, e.healthCheckPath, e.credentialSecretRefs, e.configurationVersion);
    }

    @Transactional(readOnly = true)
    public Target target(CurrentUser user, UUID id) {
        return target(find(user, id));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Target writableTarget(CurrentUser user, UUID id) {
        TargetEnvironment e = find(user, id);
        projects.requireWritable(e.project);
        return target(e);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Target runnableTarget(CurrentUser user, UUID id) {
        TargetEnvironment e = find(user, id);
        projects.requireWritable(e.project);
        if (e.status == EnvironmentStatus.DISABLED) {
            throw ApiException.conflict("ENVIRONMENT_DISABLED", "This environment is disabled. Make it active first.");
        }
        if (e.status == EnvironmentStatus.CONNECTION_ERROR || !tasks.reached(e.id, e.configurationVersion)) {
            throw ApiException.conflict("ENVIRONMENT_NOT_CONNECTED", e.status == EnvironmentStatus.CONNECTION_ERROR
                    ? "The last connection check of this environment failed. Check it again first."
                    : "This environment has not been reached since its settings changed. Check its connection first.");
        }
        return target(e);
    }

    @Transactional(readOnly = true)
    public List<Target> writableTargets(CurrentUser user, UUID projectId) {
        projects.getWritable(user, projectId);
        return environments.ofProjects(List.of(projectId)).stream().map(EnvironmentService::target).toList();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void checked(CurrentUser requester, UUID id, int version, String failure) {
        TargetEnvironment e = find(requester, id);
        EnvironmentStatus before = e.status;
        if (e.configurationVersion == version && e.status != EnvironmentStatus.DISABLED) {
            e.status = failure == null ? EnvironmentStatus.ACTIVE : EnvironmentStatus.CONNECTION_ERROR;
            refreshProject(e);
        }
        Map<String, Object> after = new TreeMap<>(Map.of("status", e.status));
        after.put("problem", failure == null ? "none" : failure);
        audit.record(requester, e.project.id(), "ENVIRONMENT", e.id, "CONNECTION_CHECKED", Map.of("status", before), after);
    }

    private void refreshProject(TargetEnvironment changed) {
        projects.connection(changed.project, environments.ofProjects(List.of(changed.project.id())).stream()
                .anyMatch(e -> e.status == EnvironmentStatus.CONNECTION_ERROR));
    }

    @Transactional(readOnly = true)
    List<View> list(CurrentUser user, UUID projectId) {
        projects.get(user, projectId);
        return viewsOf(environments.ofProjects(List.of(projectId)), user);
    }

    public static Predicate existsIn(Root<Project> project, CriteriaQuery<?> query, CriteriaBuilder cb,
                                     EnvironmentName name) {
        var sub = query.subquery(UUID.class);
        var e = sub.from(TargetEnvironment.class);
        return cb.exists(sub.select(e.get("id")).where(cb.equal(e.get("project"), project), cb.equal(e.get("name"), name)));
    }

    @Transactional(readOnly = true)
    public Map<UUID, List<View>> ofProjects(CurrentUser user, Collection<UUID> projectIds) {
        return projectIds.isEmpty() ? Map.of() : viewsOf(environments.ofProjects(projectIds), user).stream()
                .collect(Collectors.groupingBy(View::projectId));
    }

    @Transactional(readOnly = true)
    View view(CurrentUser user, UUID id) {
        return viewOf(find(user, id), user);
    }

    @Transactional
    View create(CurrentUser user, UUID projectId, Input input) {
        user.require(Role.ADMIN, Role.QA_LEAD);
        Project project = projects.getWritable(user, projectId);
        Checks checks = new Checks();
        TargetEnvironment environment = read(checks, input);
        checks.done();
        return add(user, project, environment);
    }

    public TargetEnvironmentDraft check(Checks checks, Input input) {
        return new TargetEnvironmentDraft(read(checks, input == null
                ? new Input(null, null, null, null, null, null, null, null) : input));
    }

    public static final class TargetEnvironmentDraft {
        private final TargetEnvironment environment;

        private TargetEnvironmentDraft(TargetEnvironment environment) {
            this.environment = environment;
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void addFirst(CurrentUser user, Project project, TargetEnvironmentDraft draft) {
        add(user, project, draft.environment);
    }

    @Transactional
    View update(CurrentUser user, UUID id, Input input) {
        user.require(Role.ADMIN, Role.QA_LEAD);
        TargetEnvironment e = find(user, id);
        projects.requireWritable(e.project);
        Checks checks = new Checks();
        checks.version(input.version());
        if (input.name() != null && !input.name().equals(e.name.name())) {
            checks.reject("name", "NOT_EDITABLE", "Add another environment instead of renaming this one.");
        }
        browser(checks, input.browser());
        String baseUrl = input.baseUrl() == null ? e.baseUrl : targets.check(checks, input.baseUrl());
        var prefixes = input.allowedRoutePrefixes() == null ? e.allowedRoutePrefixes
                : TargetPolicy.prefixes(checks, input.allowedRoutePrefixes());
        String health = input.healthCheckPath() == null ? e.healthCheckPath
                : TargetPolicy.healthPath(checks, input.healthCheckPath());
        var refs = input.credentialRefs() == null ? e.credentialSecretRefs : refs(checks, input.credentialRefs());
        EnvironmentStatus status = input.status() == null ? e.status
                : checks.choice("status", input.status(), EnvironmentStatus.class);
        if (status == EnvironmentStatus.CONNECTION_ERROR && e.status != status) {
            checks.reject("status", "INVALID_VALUE", "Only a connection check can set this.");
        }
        checks.done();
        if (!Objects.equals(e.version, input.version())) {
            throw ApiException.stale();
        }
        boolean changed = !baseUrl.equals(e.baseUrl) || !prefixes.equals(e.allowedRoutePrefixes)
                || !Objects.equals(health, e.healthCheckPath) || !refs.equals(e.credentialSecretRefs);
        if (changed || status != e.status) {
            var before = e.auditView();
            e.baseUrl = baseUrl;
            e.allowedRoutePrefixes = prefixes;
            e.healthCheckPath = health;
            e.credentialSecretRefs = refs;
            e.status = status;
            e.updatedAt = Instant.now();
            if (changed) {
                e.configurationVersion++;
                versions.save(new EnvironmentVersion(e, user.id()));
            }
            audit.record(user, e.project.id(), "ENVIRONMENT", e.id, "ENVIRONMENT_CHANGED", before, e.auditView());
            refreshProject(e);
            environments.saveAndFlush(e);
        }
        return viewOf(e, user);
    }

    private View add(CurrentUser user, Project project, TargetEnvironment environment) {
        environment.project = project;
        environments.saveAndFlush(environment);
        versions.save(new EnvironmentVersion(environment, user.id()));
        audit.record(user, project.id(), "ENVIRONMENT", environment.id, "ENVIRONMENT_CREATED", null,
                environment.auditView());
        return viewOf(environment, user);
    }

    private TargetEnvironment read(Checks checks, Input input) {
        TargetEnvironment e = new TargetEnvironment();
        e.name = checks.choice("name", input.name(), EnvironmentName.class);
        e.baseUrl = targets.check(checks, input.baseUrl());
        e.allowedRoutePrefixes = TargetPolicy.prefixes(checks, input.allowedRoutePrefixes());
        e.healthCheckPath = TargetPolicy.healthPath(checks, input.healthCheckPath());
        browser(checks, input.browser());
        e.credentialSecretRefs = refs(checks, input.credentialRefs());
        return e;
    }

    private static void browser(Checks checks, String browser) {
        if (browser != null && !browser.equals("CHROMIUM")) {
            checks.reject("browser", "INVALID_VALUE", "Only Chromium is supported.");
        }
    }

    private static Map<String, String> refs(Checks checks, Map<String, String> given) {
        Map<String, String> refs = new TreeMap<>();
        if (given == null) {
            return refs;
        }
        if (given.size() > 20) {
            checks.reject("credentialRefs", "TOO_MANY", "Use at most 20 references.");
            return refs;
        }
        given.forEach((name, ref) -> {
            if (name == null || !REF_NAME.matcher(name).matches()) {
                checks.reject("credentialRefs", "NAME_INVALID", "Names use capitals, numbers and _, such as QA_PASSWORD.");
            } else if (ref == null || !REF.matcher(ref).matches()) {
                checks.reject("credentialRefs", "REFERENCE_INVALID",
                        "Give a reference such as env:RG_QA_PASSWORD, never the password itself.");
            } else {
                refs.put(name, ref);
            }
        });
        return refs;
    }

    private TargetEnvironment find(CurrentUser user, UUID id) {
        return environments.find(user.workspaceId(), id).orElseThrow(ApiException::notFound);
    }
}
