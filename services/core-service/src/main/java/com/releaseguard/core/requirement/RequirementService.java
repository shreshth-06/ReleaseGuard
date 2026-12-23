package com.releaseguard.core.requirement;

import com.releaseguard.core.audit.AuditService;
import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.auth.Role;
import com.releaseguard.core.common.ApiException;
import com.releaseguard.core.common.Checks;
import com.releaseguard.core.common.Paging;
import com.releaseguard.core.project.Project;
import com.releaseguard.core.project.Projects;
import com.releaseguard.core.workspace.People;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
class RequirementService {

    record CriterionInput(String key, String description) {
    }

    record Input(UUID projectId, String title, String description, String priority, List<String> tags,
                 String sourceReference, List<CriterionInput> acceptanceCriteria, Boolean markReady, Long version) {
    }

    record ProjectRef(UUID id, String projectKey, String name, String status) {
        static ProjectRef of(Project p) {
            return new ProjectRef(p.id(), p.projectKey(), p.name(), p.status().name());
        }
    }

    record Row(UUID id, String displayKey, String title, ProjectRef project, RequirementStatus status,
               Priority priority, int revision, int criteriaCount, Instant updatedAt) {
    }

    record CriterionView(String key, String description) {
    }

    record View(UUID id, String displayKey, ProjectRef project, RequirementStatus status, int revision, String title,
                String description, Priority priority, List<String> tags, String sourceReference,
                List<CriterionView> acceptanceCriteria, String author, Instant createdAt, Instant updatedAt,
                long version) {
    }

    record Revision(int revision, String title, String description, Priority priority, List<String> tags,
                    String sourceReference, List<CriterionView> acceptanceCriteria, String author, Instant createdAt) {
    }

    record Filter(UUID projectId, String q, String status, String priority, LocalDate updatedFrom,
                  LocalDate updatedTo) {
    }

    private static final Map<String, String> SORTS = Map.of("displayKey", "displayKey", "title", "title",
            "createdAt", "createdAt", "updatedAt", "updatedAt");

    private final RequirementRepository requirements;
    private final RequirementVersionRepository versions;
    private final Projects projects;
    private final People people;
    private final AuditService audit;
    private final JsonMapper mapper;

    RequirementService(RequirementRepository requirements, RequirementVersionRepository versions, Projects projects,
                       People people, AuditService audit, JsonMapper mapper) {
        this.requirements = requirements;
        this.versions = versions;
        this.projects = projects;
        this.people = people;
        this.audit = audit;
        this.mapper = mapper;
    }

    @Transactional(readOnly = true)
    Paging.Result<Row> list(CurrentUser user, Filter f, Integer page, Integer size, String sort) {
        Checks checks = new Checks();
        Specification<Requirement> filter = (r, query, cb) -> cb.and(cb.isNull(r.get("archivedAt")),
                cb.equal(r.get("project").get("workspaceId"), user.workspaceId()));
        if (f.projectId() != null) {
            filter = filter.and((r, query, cb) -> cb.equal(r.get("project").get("id"), f.projectId()));
        }
        if (f.q() != null && !f.q().isBlank()) {
            String pattern = Paging.contains(checks.text("q", f.q(), 0, 200));
            filter = filter.and((r, query, cb) -> cb.or(cb.like(cb.lower(r.get("title")), pattern, '\\'),
                    cb.like(cb.lower(r.get("displayKey")), pattern, '\\'),
                    cb.like(cb.lower(r.get("description")), pattern, '\\')));
        }
        if (f.status() != null && !f.status().isBlank()) {
            var status = checks.choice("status", f.status(), RequirementStatus.class);
            filter = filter.and((r, query, cb) -> cb.equal(r.get("status"), status));
        }
        if (f.priority() != null && !f.priority().isBlank()) {
            var priority = checks.choice("priority", f.priority(), Priority.class);
            filter = filter.and((r, query, cb) -> cb.equal(r.get("priority"), priority));
        }
        if (f.updatedFrom() != null) {
            Instant from = f.updatedFrom().atStartOfDay().toInstant(ZoneOffset.UTC);
            filter = filter.and((r, query, cb) -> cb.greaterThanOrEqualTo(r.get("updatedAt"), from));
        }
        if (f.updatedTo() != null) {
            Instant to = f.updatedTo().plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);
            filter = filter.and((r, query, cb) -> cb.lessThan(r.get("updatedAt"), to));
        }
        checks.done();
        return Paging.Result.of(requirements.findAll(filter, Paging.request(page, size, sort, SORTS, "updatedAt,desc")),
                r -> new Row(r.id, r.displayKey, r.title, ProjectRef.of(r.project), r.status, r.priority,
                        r.currentVersion, r.criteriaCount, r.updatedAt));
    }

    @Transactional(readOnly = true)
    View view(CurrentUser user, UUID id) {
        Requirement r = find(user, id);
        return view(r, current(r));
    }

    @Transactional(readOnly = true)
    Paging.Result<Revision> revisions(CurrentUser user, UUID id, Integer page, Integer size) {
        find(user, id);
        var found = versions.findByRequirementId(id,
                Paging.request(page, size, null, Map.of("revision", "versionNumber"), "revision,desc"));
        var names = people.names(found.stream().map(v -> v.createdBy).toList());
        return Paging.Result.of(found, v -> new Revision(v.versionNumber, v.title, v.description, v.priority, v.tags,
                v.sourceReference, criteria(v), names.get(v.createdBy), v.createdAt));
    }

    @Transactional
    View create(CurrentUser user, Input input) {
        requireEditor(user);
        Checks checks = new Checks();
        if (input.projectId() == null) {
            checks.reject("projectId", "REQUIRED", "Choose a project.");
        }
        Requirement r = new Requirement();
        RequirementVersion v = read(checks, r, input, null);
        checks.done();
        r.project = projects.getWritable(user, input.projectId());
        r.displayKey = "%s-REQ-%03d".formatted(r.project.projectKey(), projects.nextRequirementNumber(r.project));
        r.createdBy = user.id();
        if (Boolean.TRUE.equals(input.markReady())) {
            r.status = RequirementStatus.READY_FOR_GENERATION;
        }
        save(user, r, v);
        audit.record(user, r.project.id(), "REQUIREMENT", r.id, "REQUIREMENT_CREATED", null, v.auditView(r.status));
        return view(r, v);
    }

    @Transactional
    View update(CurrentUser user, UUID id, Input input) {
        requireEditor(user);
        Requirement r = find(user, id);
        projects.requireWritable(r.project);
        Checks checks = new Checks();
        checks.version(input.version());
        if (input.projectId() != null && !input.projectId().equals(r.project.id())) {
            checks.reject("projectId", "NOT_EDITABLE", "A requirement cannot move to another project.");
        }
        RequirementVersion old = current(r);
        RequirementVersion v = read(checks, r, input, old);
        checks.done();
        if (!Objects.equals(r.version, input.version())) {
            throw ApiException.stale();
        }
        var before = old.auditView(r.status);
        boolean ready = Boolean.TRUE.equals(input.markReady());
        if (!v.contentHash.equals(old.contentHash)) {
            r.currentVersion++;
            r.status = ready ? RequirementStatus.READY_FOR_GENERATION : RequirementStatus.DRAFT;
            save(user, r, v);
            audit.record(user, r.project.id(), "REQUIREMENT", r.id, "REQUIREMENT_REVISED", before, v.auditView(r.status));
            return view(r, v);
        }
        return ready && r.status == RequirementStatus.DRAFT ? markReady(user, r, old) : view(r, old);
    }

    @Transactional
    View markReady(CurrentUser user, UUID id) {
        requireEditor(user);
        Requirement r = find(user, id);
        projects.requireWritable(r.project);
        if (r.status != RequirementStatus.DRAFT) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only a draft can be marked ready.");
        }
        return markReady(user, r, current(r));
    }

    @Transactional
    void delete(CurrentUser user, UUID id) {
        requireEditor(user);
        Requirement r = find(user, id);
        projects.requireWritable(r.project);
        if (r.status != RequirementStatus.DRAFT) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only a draft can be deleted.");
        }
        if (requirements.countTests(id) > 0) {
            throw ApiException.conflict("HAS_TESTS", "Tests were generated or written for an earlier revision, so this requirement is kept.");
        }
        r.archivedAt = Instant.now();
        requirements.saveAndFlush(r);
        audit.record(user, r.project.id(), "REQUIREMENT", r.id, "REQUIREMENT_DELETED", current(r).auditView(r.status), null);
    }

    private View markReady(CurrentUser user, Requirement r, RequirementVersion v) {
        var before = v.auditView(r.status);
        r.status = RequirementStatus.READY_FOR_GENERATION;
        r.updatedAt = Instant.now();
        requirements.saveAndFlush(r);
        audit.record(user, r.project.id(), "REQUIREMENT", r.id, "REQUIREMENT_READY", before, v.auditView(r.status));
        return view(r, v);
    }

    private RequirementVersion read(Checks checks, Requirement r, Input input, RequirementVersion old) {
        RequirementVersion v = new RequirementVersion();
        v.title = old != null && input.title() == null ? old.title : checks.line("title", input.title(), 5, 120);
        v.description = old != null && input.description() == null ? old.description
                : checks.text("description", input.description(), 25, 8000);
        v.priority = input.priority() == null ? old == null ? Priority.MEDIUM : old.priority
                : checks.choice("priority", input.priority(), Priority.class);
        v.tags = input.tags() == null ? old == null ? List.of() : old.tags : tags(checks, input.tags());
        v.sourceReference = old != null && input.sourceReference() == null ? old.sourceReference
                : source(checks, input.sourceReference());
        List<CriterionInput> given = old != null && input.acceptanceCriteria() == null
                ? old.criteria.stream().map(c -> new CriterionInput(c.criterionKey, c.description)).toList()
                : input.acceptanceCriteria();
        criteria(checks, r, v, given, old);
        v.contentHash = hash(v);
        return v;
    }

    private static void criteria(Checks checks, Requirement r, RequirementVersion v, List<CriterionInput> given,
                                 RequirementVersion old) {
        if (given == null || given.isEmpty()) {
            checks.reject("acceptanceCriteria", "REQUIRED", "Add at least one acceptance criterion.");
            return;
        }
        if (given.size() > 30) {
            checks.reject("acceptanceCriteria", "TOO_MANY", "Use at most 30 acceptance criteria.");
            return;
        }
        Set<String> available = old == null ? new HashSet<>()
                : old.criteria.stream().map(c -> c.criterionKey).collect(Collectors.toCollection(HashSet::new));
        for (int i = 0; i < given.size(); i++) {
            String field = "acceptanceCriteria[" + i + "]";
            CriterionInput in = given.get(i) == null ? new CriterionInput(null, null) : given.get(i);
            AcceptanceCriterion c = new AcceptanceCriterion();
            c.requirementVersion = v;
            c.description = checks.text(field + ".description", in.description(), 5, 1000);
            c.sequenceNo = i + 1;
            if (in.key() == null) {
                c.criterionKey = "AC-%02d".formatted(++r.lastCriterionNumber);
                if (r.lastCriterionNumber > 999) {
                    checks.reject(field, "TOO_MANY", "This requirement has used all 999 criterion IDs. Create a new one.");
                }
            } else if (available.remove(in.key())) {
                c.criterionKey = in.key();
            } else {
                checks.reject(field + ".key", "UNKNOWN_CRITERION", "Leave the ID out for a new criterion.");
            }
            v.criteria.add(c);
        }
        r.criteriaCount = given.size();
    }

    private static List<String> tags(Checks checks, List<String> given) {
        Set<String> tags = new LinkedHashSet<>();
        for (String tag : given) {
            String slug = tag == null ? "" : tag.strip().toLowerCase(Locale.ROOT)
                    .replaceAll("[\\s_]+", "-").replaceAll("[^\\p{L}\\p{N}-]", "").replaceAll("-{2,}", "-")
                    .replaceAll("^-|-$", "");
            if (slug.isEmpty() || slug.codePointCount(0, slug.length()) > 30) {
                checks.reject("tags", "INVALID_TAG", "Each tag needs 1 to 30 letters or numbers.");
            } else {
                tags.add(slug);
            }
        }
        if (tags.size() > 10) {
            checks.reject("tags", "TOO_MANY", "Use at most 10 tags.");
        }
        return List.copyOf(tags);
    }

    private static String source(Checks checks, String value) {
        String source = checks.line("sourceReference", value, 0, 500);
        if (source.matches("(?i)[a-z][a-z0-9+.-]*:\\S.*")) {
            boolean web = false;
            try {
                URI uri = URI.create(source);
                web = uri.getHost() != null && Set.of("http", "https").contains(uri.getScheme().toLowerCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                // Shreshth :: Reported below.
            }
            if (!web) {
                checks.reject("sourceReference", "URL_INVALID", "Links must start with http:// or https://.");
            }
        }
        return source.isEmpty() ? null : source;
    }

    private String hash(RequirementVersion v) {
        List<Object> content = new ArrayList<>(List.of(v.title, v.description, String.valueOf(v.priority), v.tags,
                v.sourceReference == null ? "" : v.sourceReference));
        v.criteria.forEach(c -> content.add(List.of(String.valueOf(c.criterionKey), c.description)));
        try {
            byte[] json = mapper.writeValueAsString(content).getBytes(StandardCharsets.UTF_8);
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void save(CurrentUser user, Requirement r, RequirementVersion v) {
        r.title = v.title;
        r.description = v.description;
        r.priority = v.priority;
        r.updatedAt = Instant.now();
        requirements.saveAndFlush(r);
        v.requirementId = r.id;
        v.versionNumber = r.currentVersion;
        v.createdBy = user.id();
        versions.saveAndFlush(v);
    }

    private View view(Requirement r, RequirementVersion v) {
        return new View(r.id, r.displayKey, ProjectRef.of(r.project), r.status, r.currentVersion, v.title,
                v.description, v.priority, v.tags, v.sourceReference, criteria(v),
                people.names(List.of(r.createdBy)).get(r.createdBy), r.createdAt, r.updatedAt, r.version);
    }

    private static List<CriterionView> criteria(RequirementVersion v) {
        return v.criteria.stream().map(c -> new CriterionView(c.criterionKey, c.description)).toList();
    }

    private RequirementVersion current(Requirement r) {
        return versions.findByRequirementIdAndVersionNumber(r.id, r.currentVersion);
    }

    private Requirement find(CurrentUser user, UUID id) {
        return requirements.find(user.workspaceId(), id).orElseThrow(ApiException::notFound);
    }

    private static void requireEditor(CurrentUser user) {
        user.require(Role.ADMIN, Role.QA_LEAD, Role.QA_ENGINEER, Role.DEVELOPER);
    }
}
