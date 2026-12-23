package com.releaseguard.core.project;

import com.releaseguard.core.audit.AuditService;
import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.auth.Role;
import com.releaseguard.core.common.ApiException;
import com.releaseguard.core.common.Checks;
import com.releaseguard.core.common.Paging;
import com.releaseguard.core.environment.EnvironmentName;
import com.releaseguard.core.environment.EnvironmentService;
import com.releaseguard.core.workspace.People;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ProjectService {

    record Input(String projectKey, String name, String description, UUID ownerUserId,
                 EnvironmentService.Input initialEnvironment, Long version) {
    }

    record Owner(UUID id, String displayName) {
    }

    record LatestRun(UUID id, String displayKey, String status, Instant queuedAt) {
    }

    record View(UUID id, String projectKey, String name, String description, ProjectStatus status, Owner owner,
                List<EnvironmentService.View> environments, int requirementCount, int testCaseCount, LatestRun latestRun, Instant createdAt, Instant updatedAt, Instant archivedAt,
                long version) {
    }

    private static final Map<String, String> SORTS =
            Map.of("name", "name", "projectKey", "projectKey", "createdAt", "createdAt", "updatedAt", "updatedAt");

    private final ProjectRepository projects;
    private final Projects access;
    private final EnvironmentService environments;
    private final People people;
    private final AuditService audit;
    private final JdbcClient jdbc;

    ProjectService(ProjectRepository projects, Projects access, EnvironmentService environments, People people,
                   AuditService audit, JdbcClient jdbc) {
        this.jdbc = jdbc;
        this.projects = projects;
        this.access = access;
        this.environments = environments;
        this.people = people;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    Paging.Result<View> list(CurrentUser user, String q, String status, String environment, Integer page, Integer size,
                             String sort) {
        Checks checks = new Checks();
        Specification<Project> filter = (p, query, cb) -> cb.equal(p.get("workspaceId"), user.workspaceId());
        if (q != null && !q.isBlank()) {
            String pattern = Paging.contains(checks.text("q", q, 0, 200));
            filter = filter.and((p, query, cb) -> cb.or(cb.like(cb.lower(p.get("name")), pattern, '\\'),
                    cb.like(cb.lower(p.get("description")), pattern, '\\'),
                    cb.like(cb.lower(p.get("projectKey")), pattern, '\\')));
        }
        if (status != null && !status.isBlank()) {
            ProjectStatus wanted = checks.choice("status", status, ProjectStatus.class);
            filter = filter.and((p, query, cb) -> cb.equal(p.get("status"), wanted));
        }
        if (environment != null && !environment.isBlank()) {
            EnvironmentName wanted = checks.choice("environment", environment, EnvironmentName.class);
            filter = filter.and((p, query, cb) -> EnvironmentService.existsIn(p, query, cb, wanted));
        }
        checks.done();
        var found = projects.findAll(filter, Paging.request(page, size, sort, SORTS, "updatedAt,desc"));
        return Paging.Result.of(found, views(user, found.getContent())::get);
    }

    @Transactional(readOnly = true)
    View view(CurrentUser user, UUID id) {
        return view(user, access.get(user, id));
    }

    @Transactional
    View create(CurrentUser user, Input input) {
        user.require(Role.ADMIN, Role.QA_LEAD);
        Checks checks = new Checks();
        Project project = new Project();
        project.workspaceId = user.workspaceId();
        project.projectKey = checks.line("projectKey", input.projectKey(), 2, 12).toUpperCase(Locale.ROOT);
        if (project.projectKey.length() >= 2 && !project.projectKey.matches("[A-Z0-9][A-Z0-9-]*[A-Z0-9]")) {
            checks.reject("projectKey", "INVALID_CHARACTERS", "Use letters, numbers and hyphens, without a hyphen at either end.");
        }
        project.name = checks.line("name", input.name(), 3, 80);
        project.description = checks.text("description", input.description(), 0, 500);
        project.ownerUserId = owner(checks, user, input.ownerUserId() == null ? user.id() : input.ownerUserId());
        Checks environmentChecks = checks.within("initialEnvironment");
        var environment = environments.check(environmentChecks, input.initialEnvironment());
        checks.done();
        projects.saveAndFlush(project);
        audit.record(user, project.id, "PROJECT", project.id, "PROJECT_CREATED", null, auditView(project));
        environments.addFirst(user, project, environment);
        return view(user, project);
    }

    @Transactional
    View update(CurrentUser user, UUID id, Input input) {
        user.require(Role.ADMIN, Role.QA_LEAD);
        Project project = access.getWritable(user, id);
        Checks checks = new Checks();
        checks.version(input.version());
        if (input.projectKey() != null && !input.projectKey().equals(project.projectKey)) {
            checks.reject("projectKey", "NOT_EDITABLE", "The key is part of requirement IDs and cannot change.");
        }
        if (input.initialEnvironment() != null) {
            checks.reject("initialEnvironment", "NOT_EDITABLE", "Edit the environment itself.");
        }
        String name = input.name() == null ? project.name : checks.line("name", input.name(), 3, 80);
        String description = input.description() == null ? project.description
                : checks.text("description", input.description(), 0, 500);
        UUID owner = input.ownerUserId() == null || input.ownerUserId().equals(project.ownerUserId)
                ? project.ownerUserId : owner(checks, user, input.ownerUserId());
        checks.done();
        requireCurrent(project, input.version());
        var before = auditView(project);
        project.name = name;
        project.description = description;
        project.ownerUserId = owner;
        return save(user, project, "PROJECT_CHANGED", before);
    }

    @Transactional
    View archive(CurrentUser user, UUID id) {
        return setArchived(user, id, true);
    }

    @Transactional
    View restore(CurrentUser user, UUID id) {
        return setArchived(user, id, false);
    }

    private View setArchived(CurrentUser user, UUID id, boolean archive) {
        user.require(Role.ADMIN, Role.QA_LEAD);
        Project project = access.get(user, id);
        if (archive == (project.status == ProjectStatus.ARCHIVED)) {
            throw ApiException.conflict("INVALID_TRANSITION",
                    archive ? "This project is already archived." : "This project is not archived.");
        }
        var before = auditView(project);
        project.status = archive ? ProjectStatus.ARCHIVED : ProjectStatus.ACTIVE;
        project.archivedAt = archive ? Instant.now() : null;
        return save(user, project, archive ? "PROJECT_ARCHIVED" : "PROJECT_RESTORED", before);
    }

    private View save(CurrentUser user, Project project, String action, Map<String, Object> before) {
        var after = auditView(project);
        if (!before.equals(after)) {
            project.updatedAt = Instant.now();
            projects.saveAndFlush(project);
            audit.record(user, project.id, "PROJECT", project.id, action, before, after);
        }
        return view(user, project);
    }

    private UUID owner(Checks checks, CurrentUser user, UUID owner) {
        if (!people.isActiveMember(user.workspaceId(), owner)) {
            checks.reject("ownerUserId", "INVALID_VALUE", "Choose an active member of this workspace.");
        }
        return owner;
    }

    private static void requireCurrent(Project project, Long version) {
        if (!Objects.equals(project.version, version)) {
            throw ApiException.stale();
        }
    }

    private Map<String, Object> auditView(Project project) {
        return project.auditView(people.names(List.of(project.ownerUserId)).get(project.ownerUserId));
    }

    private View view(CurrentUser user, Project project) {
        return views(user, List.of(project)).get(project);
    }

    private Map<UUID, LatestRun> latestRuns(List<UUID> ids) {
        Map<UUID, LatestRun> found = new HashMap<>();
        if (!ids.isEmpty()) {
            jdbc.sql("SELECT DISTINCT ON (project_id) project_id, id, display_key, status, queued_at FROM test_runs WHERE project_id IN (:ids) ORDER BY project_id, queued_at DESC, id")
                    .param("ids", ids).query(r -> {
                        found.put(r.getObject("project_id", UUID.class), new LatestRun(r.getObject("id", UUID.class), r.getString("display_key"), r.getString("status"),
                                r.getObject("queued_at", OffsetDateTime.class).toInstant()));
                    });
        }
        return found;
    }

    private Map<Project, View> views(CurrentUser user, List<Project> page) {
        var names = people.names(page.stream().map(p -> p.ownerUserId).toList());
        var targets = environments.ofProjects(user, page.stream().map(p -> p.id).toList());
        var latest = latestRuns(page.stream().map(p -> p.id).toList());
        return page.stream().collect(Collectors.toMap(p -> p, p -> new View(p.id, p.projectKey, p.name,
                p.description, p.status, new Owner(p.ownerUserId, names.get(p.ownerUserId)),
                targets.getOrDefault(p.id, List.of()), p.requirementCount, p.testCaseCount, latest.get(p.id), p.createdAt, p.updatedAt, p.archivedAt, p.version)));
    }
}
