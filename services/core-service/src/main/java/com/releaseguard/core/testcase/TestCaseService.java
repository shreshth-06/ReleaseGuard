package com.releaseguard.core.testcase;

import com.releaseguard.core.audit.AuditService;
import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.auth.Role;
import com.releaseguard.core.common.ApiError.FieldViolation;
import com.releaseguard.core.common.ApiException;
import com.releaseguard.core.common.Checks;
import com.releaseguard.core.common.Paging;
import com.releaseguard.core.environment.EnvironmentService;
import com.releaseguard.core.environment.EnvironmentService.Target;
import com.releaseguard.core.project.Project;
import com.releaseguard.core.project.Projects;
import com.releaseguard.core.requirement.Priority;
import com.releaseguard.core.requirement.Requirements;
import com.releaseguard.core.requirement.Requirements.Criterion;
import com.releaseguard.core.testcase.PlanChecker.Plan;
import com.releaseguard.core.testcase.PlanChecker.Problem;
import com.releaseguard.core.testcase.TestCases.Row;
import com.releaseguard.core.testcase.TestCases.Version;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TestCaseService {

    enum Status { DRAFT, NEEDS_REVIEW, NEEDS_INPUT, APPROVED, REJECTED, ARCHIVED }

    record Input(UUID projectId, UUID environmentId, UUID requirementId, String title, String objective, String testType, String priority,
                 List<String> criterionIds, List<String> preconditions, List<Step> steps, List<Step> expectedAssertions,
                 List<String> questions, Boolean submit, Long version) {
        Content content() {
            return new Content(title, objective, testType, priority, criterionIds, preconditions, steps, expectedAssertions, questions);
        }
    }

    record CriterionView(String key, String description) {
    }

    record ProblemView(String at, String code, String message) {
    }

    record View(Row summary, Version current, List<ProblemView> problems, List<CriterionView> criteria) {
    }

    record BulkItem(UUID testCaseId, UUID versionId, Long version) {
    }

    public record Proposal(UUID testCaseId, String refused) {
    }

    private static final Map<String, String> SORTS = Map.of("displayKey", "c.display_key", "title", "lower(v.title)", "updatedAt", "c.updated_at");

    private final TestCases cases;
    private final PlanChecker checker;
    private final Projects projects;
    private final EnvironmentService environments;
    private final Requirements requirements;
    private final AuditService audit;

    TestCaseService(TestCases cases, PlanChecker checker, Projects projects, EnvironmentService environments, Requirements requirements,
                    AuditService audit) {
        this.cases = cases;
        this.checker = checker;
        this.projects = projects;
        this.environments = environments;
        this.requirements = requirements;
        this.audit = audit;
    }

    private static void requireReviewer(CurrentUser user) {
        user.require(Role.ADMIN, Role.QA_LEAD, Role.QA_ENGINEER);
    }

    @Transactional(readOnly = true)
    Paging.Result<Row> list(CurrentUser user, TestCases.Filter f, Integer page, Integer size, String sort) {
        Checks checks = new Checks();
        int p = checks.number("page", page == null ? 0 : page, 0, 1_000_000);
        int s = checks.number("size", size == null ? 20 : size, 1, 100);
        String q = f.q() == null || f.q().isBlank() ? null : checks.text("q", f.q(), 0, 200);
        String status = choice(checks, "status", f.status(), Status.class);
        String priority = choice(checks, "priority", f.priority(), Priority.class);
        String type = choice(checks, "testType", f.testType(), PlanChecker.TestType.class);
        String[] parts = (sort == null || sort.isBlank() ? "updatedAt,desc" : sort).split(",", 2);
        String column = SORTS.get(parts[0]);
        if (column == null || parts.length == 2 && !List.of("asc", "desc").contains(parts[1])) {
            checks.reject("sort", "INVALID_VALUE", "Sort by displayKey, title or updatedAt.");
        }
        checks.done();
        return cases.list(user.workspaceId(), new TestCases.Filter(f.projectId(), f.environmentId(), f.requirementId(), q, status, priority, type),
                column + (parts.length == 2 && parts[1].equals("desc") ? " DESC" : ""), p, s);
    }

    private static <E extends Enum<E>> String choice(Checks checks, String field, String value, Class<E> type) {
        E found = value == null || value.isBlank() ? null : checks.choice(field, value, type);
        return found == null ? null : found.name();
    }

    private Row find(CurrentUser user, UUID id) {
        return cases.find(user.workspaceId(), id).orElseThrow(ApiException::notFound);
    }

    @Transactional(readOnly = true)
    View view(CurrentUser user, UUID id) {
        return viewOf(user, find(user, id));
    }

    private View viewOf(CurrentUser user, Row row) {
        Version current = cases.version(row.id(), row.versionNumber());
        var criteria = criteria(row, current);
        boolean decided = Set.of("APPROVED", "REJECTED", "ARCHIVED").contains(row.status());
        var problems = decided ? List.<ProblemView>of() : recheck(user, current, criteria).problems().stream()
                .map(p -> new ProblemView(p.at(), p.code(), p.message())).toList();
        return new View(row, current, problems, criteria.stream().map(c -> new CriterionView(c.key(), c.description())).toList());
    }

    private List<Criterion> criteria(Row row, Version version) {
        return row.requirement() == null ? List.of() : requirements.criteriaOf(row.requirement().id(), version.requirementRevision());
    }

    private Plan recheck(CurrentUser user, Version version, List<Criterion> criteria) {
        return checker.check(PlanChecker.contentOf(version.plan(), version.questions()), environments.target(user, version.environmentId()),
                version.requirementRevision() == null ? null : keys(criteria));
    }

    private static Set<String> keys(List<Criterion> criteria) {
        return criteria.stream().map(Criterion::key).collect(Collectors.toSet());
    }

    @Transactional(readOnly = true)
    List<Version> versions(CurrentUser user, UUID id) {
        return cases.versions(find(user, id).id());
    }

    @Transactional
    View create(CurrentUser user, Input input) {
        requireReviewer(user);
        Checks checks = new Checks();
        if (input.projectId() == null) {
            checks.reject("projectId", "REQUIRED", "Choose a project.");
        }
        if (input.environmentId() == null) {
            checks.reject("environmentId", "REQUIRED", "Choose an environment.");
        }
        checks.done();
        Project project = projects.getWritable(user, input.projectId());
        Target target = environments.writableTarget(user, input.environmentId());
        var requirement = input.requirementId() == null ? null : requirements.lock(user, input.requirementId());
        if (!target.projectId().equals(project.id()) || requirement != null && !requirement.projectId().equals(project.id())) {
            throw ApiException.notFound();
        }
        List<Criterion> criteria = requirement == null ? List.of() : requirements.criteria(requirement.versionId());
        Plan plan = accepted(checker.check(input.content(), target, requirement == null ? null : keys(criteria)));
        String status = statusOf(plan, Boolean.TRUE.equals(input.submit()));
        UUID id = cases.add(project.id(), project.projectKey(), requirement == null ? null : requirement.id(), null, status, user.id());
        cases.addVersion(id, 1, requirement == null ? null : requirement.versionId(), target.id(), plan, status, criteria, user.id());
        Row saved = find(user, id);
        audit.record(user, project.id(), "TEST_CASE", id, "TEST_CASE_CREATED", null, describe(saved, plan.hash()));
        return viewOf(user, saved);
    }

    private static Plan accepted(Plan plan) {
        Checks checks = new Checks();
        plan.problems().stream().filter(p -> !p.code().equals(PlanChecker.NOT_VERIFIED)).forEach(p -> checks.reject(p.at(), p.code(), p.message()));
        checks.done();
        return plan;
    }

    private static String statusOf(Plan plan, boolean submit) {
        return !submit ? "DRAFT" : plan.complete() ? "NEEDS_REVIEW" : "NEEDS_INPUT";
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Proposal propose(CurrentUser user, UUID jobId, Requirements.Current requirement, List<Criterion> criteria, Target target, Content content) {
        Plan plan = checker.check(content, target, keys(criteria));
        var fatal = plan.problems().stream().filter(p -> !p.open()).map(Problem::code).findFirst();
        if (fatal.isPresent()) {
            return new Proposal(null, fatal.get());
        }
        if (cases.same(requirement.id(), plan.fingerprint()).isPresent()) {
            return new Proposal(null, "DUPLICATE");
        }
        Project project = projects.getWritable(user, requirement.projectId());
        String status = statusOf(plan, true);
        UUID id = cases.add(project.id(), project.projectKey(), requirement.id(), jobId, status, user.id());
        cases.addVersion(id, 1, requirement.versionId(), target.id(), plan, status, criteria, user.id());
        audit.record(user, project.id(), "TEST_CASE", id, "TEST_CASE_PROPOSED", null, describe(find(user, id), plan.hash()));
        return new Proposal(id, null);
    }

    private Row open(CurrentUser user, UUID id, Long version) {
        requireReviewer(user);
        Checks checks = new Checks();
        checks.version(version);
        checks.done();
        Row seen = find(user, id);
        projects.getWritable(user, seen.project().id());
        if (seen.requirement() != null) {
            requirements.lock(user, seen.requirement().id());
        }
        Row row = cases.lock(user.workspaceId(), id).orElseThrow(ApiException::notFound);
        if (row.version() != version) {
            throw ApiException.stale();
        }
        if (row.status().equals("ARCHIVED")) {
            throw ApiException.conflict("INVALID_TRANSITION", "This test case is archived.");
        }
        return row;
    }

    @Transactional
    View edit(CurrentUser user, UUID id, Input input) {
        Row row = open(user, id, input.version());
        if (input.projectId() != null || input.environmentId() != null || input.requirementId() != null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "NOT_EDITABLE", "Project, environment and requirement cannot change. Add another test case.");
        }
        Version current = cases.version(id, row.versionNumber());
        Target target = environments.writableTarget(user, current.environmentId());
        var requirement = row.requirement() == null ? null : requirements.get(user, row.requirement().id());
        List<Criterion> criteria = requirement == null ? List.of() : requirements.criteria(requirement.versionId());
        Plan plan = accepted(checker.check(input.content(), target, requirement == null ? null : keys(criteria)));
        String status = statusOf(plan, Boolean.TRUE.equals(input.submit()));
        boolean same = plan.hash().equals(current.contentHash()) && plan.questions().equals(current.questions())
                && (requirement == null || requirement.revision() == current.requirementRevision());
        if (same && (row.status().equals("APPROVED") || row.status().equals(status))) {
            return viewOf(user, row);
        }
        var before = describe(row, current.contentHash());
        if (same && !row.status().equals("REJECTED")) {
            cases.setVersionStatus(current.id(), status);
            cases.setStatus(id, status, row.versionNumber());
        } else {
            cases.addVersion(id, row.versionNumber() + 1, requirement == null ? null : requirement.versionId(), target.id(), plan, status, criteria, user.id());
            cases.setStatus(id, status, row.versionNumber() + 1);
        }
        return saved(user, id, "TEST_CASE_CHANGED", before, false, null);
    }

    private View saved(CurrentUser user, UUID id, String action, Map<String, Object> before, boolean review, String reason) {
        Row after = find(user, id);
        View view = viewOf(user, after);
        var described = describe(after, view.current().contentHash());
        if (reason != null) {
            described.put("reason", reason);
        }
        audit.record(user, after.project().id(), "TEST_CASE", id, action, before, described);
        if (after.requirement() != null) {
            requirements.reviewed(user, after.requirement().id(), review);
        }
        return view;
    }

    private Row undecided(CurrentUser user, UUID id, UUID versionId, Long version) {
        Row row = open(user, id, version);
        if (!row.versionId().equals(versionId)) {
            throw ApiException.stale();
        }
        return row;
    }

    @Transactional
    View approve(CurrentUser user, UUID id, UUID versionId, Long version) {
        Row row = undecided(user, id, versionId, version);
        if (Set.of("APPROVED", "REJECTED", "DRAFT").contains(row.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", row.status().equals("DRAFT") ? "Save this draft for review first." : "This version is already decided.");
        }
        Version current = cases.version(id, row.versionNumber());
        Plan plan = recheck(user, current, criteria(row, current));
        List<FieldViolation> wrong = new ArrayList<>(plan.problems().stream().map(p -> new FieldViolation(p.at(), p.code(), p.message())).toList());
        if (!plan.questions().isEmpty()) {
            wrong.add(new FieldViolation("questions", "QUESTIONS_OPEN", "Answer the open questions first. Edit the test and remove each one that is settled."));
        }
        if (wrong.isEmpty() && !plan.hash().equals(current.contentHash())) {
            wrong.add(new FieldViolation("steps", "PLAN_CHANGED", "The stored elements changed. Edit and save this test again."));
        }
        if (!wrong.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "TEST_PLAN_NOT_EXECUTABLE", "This test cannot be approved yet.", wrong);
        }
        cases.decide(current.id(), "APPROVED", user.id(), null);
        cases.setStatus(id, "APPROVED", row.versionNumber());
        return saved(user, id, "TEST_CASE_APPROVED", describe(row, current.contentHash()), true, null);
    }

    @Transactional
    View reject(CurrentUser user, UUID id, UUID versionId, Long version, String reason) {
        requireReviewer(user);
        Checks checks = new Checks();
        String text = checks.text("reason", reason, 10, 500);
        checks.done();
        Row row = undecided(user, id, versionId, version);
        if (!Set.of("NEEDS_REVIEW", "NEEDS_INPUT").contains(row.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only a test that waits for review can be rejected.");
        }
        cases.decide(versionId, "REJECTED", user.id(), text);
        cases.setStatus(id, "REJECTED", row.versionNumber());
        return saved(user, id, "TEST_CASE_REJECTED", describe(row, null), true, text);
    }

    @Transactional
    View archive(CurrentUser user, UUID id, Long version) {
        Row row = open(user, id, version);
        cases.setStatus(id, "ARCHIVED", row.versionNumber());
        return saved(user, id, "TEST_CASE_ARCHIVED", describe(row, null), false, null);
    }

    @Transactional
    int approveAll(CurrentUser user, List<BulkItem> items) {
        requireReviewer(user);
        Checks checks = new Checks();
        if (items == null || items.isEmpty() || items.size() > 50 || items.stream().anyMatch(i -> i == null || i.testCaseId() == null || i.versionId() == null || i.version() == null)
                || items.stream().map(BulkItem::testCaseId).distinct().count() != items.size()) {
            checks.reject("items", "INVALID_VALUE", "Choose 1 to 50 different test cases.");
        }
        checks.done();
        List<FieldViolation> wrong = new ArrayList<>();
        // Shreshth :: Requirements are locked before test cases, always in one order, to avoid deadlocks.
        items.stream().map(i -> find(user, i.testCaseId())).filter(r -> r.requirement() != null).map(r -> r.requirement().id()).distinct().sorted()
                .forEach(r -> requirements.lock(user, r));
        for (BulkItem item : items.stream().sorted(java.util.Comparator.comparing(BulkItem::testCaseId)).toList()) {
            try {
                approve(user, item.testCaseId(), item.versionId(), item.version());
            } catch (ApiException e) {
                wrong.add(new FieldViolation("items[" + items.indexOf(item) + "]", e.code(), find(user, item.testCaseId()).displayKey() + ": " + e.getMessage()));
            }
        }
        if (!wrong.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "TEST_PLAN_NOT_EXECUTABLE", "Nothing was approved, because some tests cannot be approved yet.", wrong);
        }
        return items.size();
    }

    public record Runnable(UUID testCaseId, UUID versionId, String displayKey, Map<String, Object> plan, String contentHash, UUID approvedBy, Instant approvedAt) {
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<Runnable> runnable(CurrentUser user, Target target, List<UUID> versions) {
        List<FieldViolation> wrong = new ArrayList<>();
        List<Runnable> found = new ArrayList<>();
        for (int i = 0; i < versions.size(); i++) {
            String at = "testCaseVersionIds[" + i + "]";
            var approval = cases.approval(user.workspaceId(), target.projectId(), versions.get(i)).orElse(null);
            if (approval == null) {
                wrong.add(new FieldViolation(at, "NOT_FOUND", "This test is not part of this project."));
                continue;
            }
            Version version = cases.version(approval.testCaseId(), approval.versionNumber());
            Row row = find(user, approval.testCaseId());
            if (approval.approvedBy() == null || !version.status().equals("APPROVED") || row.status().equals("ARCHIVED")) {
                wrong.add(new FieldViolation(at, "NOT_APPROVED", row.displayKey() + ": only an approved version can run."));
            } else if (!version.environmentId().equals(target.id())) {
                wrong.add(new FieldViolation(at, "WRONG_ENVIRONMENT", row.displayKey() + ": this test was written for another environment."));
            } else {
                Plan plan = recheck(user, version, criteria(row, version));
                if (!plan.problems().isEmpty()) {
                    wrong.add(new FieldViolation(at, plan.problems().getFirst().code(), row.displayKey() + ": " + plan.problems().getFirst().message()));
                } else if (!plan.hash().equals(version.contentHash())) {
                    wrong.add(new FieldViolation(at, "PLAN_CHANGED", row.displayKey() + ": the stored elements changed. Edit and approve it again."));
                } else {
                    found.add(new Runnable(row.id(), version.id(), row.displayKey(), version.plan(), version.contentHash(), approval.approvedBy(), approval.approvedAt()));
                }
            }
        }
        if (!wrong.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "TEST_NOT_RUNNABLE", "Some of these tests cannot run.", wrong);
        }
        return found;
    }

    private static Map<String, Object> describe(Row row, String hash) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("testCase", row.displayKey());
        map.put("version", row.versionNumber());
        map.put("title", row.title());
        map.put("status", row.status());
        if (hash != null) {
            map.put("contentHash", hash);
        }
        return map;
    }

    @Transactional(readOnly = true)
    public List<TestCases.Covered> coverage(UUID requirementVersion) {
        return cases.coverage(requirementVersion);
    }

    @Transactional(readOnly = true)
    public List<Row> ofRequirement(CurrentUser user, UUID requirement) {
        return cases.ofRequirement(user.workspaceId(), requirement);
    }
}
