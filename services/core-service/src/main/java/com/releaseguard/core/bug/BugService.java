package com.releaseguard.core.bug;

import com.releaseguard.core.audit.AuditService;
import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.auth.Role;
import com.releaseguard.core.bug.Bugs.Content;
import com.releaseguard.core.bug.Bugs.Detail;
import com.releaseguard.core.bug.Bugs.Filter;
import com.releaseguard.core.bug.Bugs.Level;
import com.releaseguard.core.bug.Bugs.Origin;
import com.releaseguard.core.bug.Bugs.Row;
import com.releaseguard.core.bug.Bugs.Status;
import com.releaseguard.core.common.ApiException;
import com.releaseguard.core.common.Checks;
import com.releaseguard.core.common.Paging;
import com.releaseguard.core.investigation.InvestigationService;
import com.releaseguard.core.project.Project;
import com.releaseguard.core.project.Projects;
import com.releaseguard.core.run.FailedResults;
import com.releaseguard.core.workspace.People;
import com.releaseguard.core.workspace.WorkspaceService;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BugService {

    record Input(UUID projectId, UUID testCaseId, UUID requirementId, UUID resultId, String title, String severity, String priority, String observedBehaviour, String expectedBehaviour,
                 List<String> reproductionSteps, UUID assigneeId, List<UUID> evidence) {
    }

    record Edit(Long version, String title, String severity, String priority, String observedBehaviour, String expectedBehaviour, List<String> reproductionSteps, UUID assigneeId) {
    }

    record Move(Long version, String status, String note) {
    }

    record FixDecision(Long version, UUID runId, String outcome, String note) {
    }

    record NoteInput(String text) {
    }

    record Query(String q, String status, String severity, String priority, UUID assigneeId, UUID projectId, String from, String to) {
    }

    record Page(List<Row> items, int page, int size, long totalItems, int totalPages, Map<String, Integer> counts, List<People.Person> people) {
    }

    private static final int MOST_STEPS = 30;
    private static final int MOST_FILES = 20;

    private final Bugs bugs;
    private final FixChecks fixes;
    private final BugDrafts drafts;
    private final FailedResults results;
    private final InvestigationService investigations;
    private final Projects projects;
    private final People people;
    private final WorkspaceService workspaces;
    private final AuditService audit;

    BugService(Bugs bugs, FixChecks fixes, BugDrafts drafts, FailedResults results, InvestigationService investigations, Projects projects, People people, WorkspaceService workspaces, AuditService audit) {
        this.bugs = bugs;
        this.fixes = fixes;
        this.drafts = drafts;
        this.results = results;
        this.investigations = investigations;
        this.projects = projects;
        this.people = people;
        this.workspaces = workspaces;
        this.audit = audit;
    }

    private static void requireWriter(CurrentUser user) {
        user.require(Role.ADMIN, Role.QA_LEAD, Role.QA_ENGINEER, Role.DEVELOPER);
    }

    @Transactional(readOnly = true)
    BugDrafts.Draft draft(CurrentUser user, UUID resultId) {
        requireWriter(user);
        var result = ended(user, resultId);
        Project project = projects.get(user, result.projectId());
        return drafts.from(user.workspaceId(), result, new Bugs.ProjectRef(project.id(), project.projectKey(), project.name()));
    }

    private FailedResults.Result ended(CurrentUser user, UUID resultId) {
        var result = results.find(user.workspaceId(), resultId).orElseThrow(ApiException::notFound);
        if (!result.runEnded()) {
            throw ApiException.conflict("INVALID_TRANSITION", "This run has not ended yet.");
        }
        return result;
    }

    @Transactional
    Detail create(CurrentUser user, Input input) {
        return create(user, input, null);
    }

    @Transactional
    Detail createFrom(CurrentUser user, UUID investigationId, Input input) {
        var reviewed = investigations.forBug(user, investigationId);
        if (input.resultId() != null && !input.resultId().equals(reviewed.resultId()) || input.projectId() != null || input.testCaseId() != null || input.requirementId() != null) {
            Checks checks = new Checks();
            checks.reject("resultId", "INVALID_VALUE", "The project, test and result come from the investigation.");
            checks.done();
        }
        return create(user, new Input(null, null, null, reviewed.resultId(), input.title(), input.severity(), input.priority(), input.observedBehaviour(), input.expectedBehaviour(),
                input.reproductionSteps(), input.assigneeId(), input.evidence()), reviewed.id());
    }

    private Detail create(CurrentUser user, Input input, UUID investigationId) {
        requireWriter(user);
        Checks checks = new Checks();
        boolean linked = input.resultId() != null;
        Content content = content(user, checks, linked, input.title(), input.severity(), input.priority(), input.observedBehaviour(), input.expectedBehaviour(), input.reproductionSteps(), input.assigneeId());
        if (!linked && input.projectId() == null) {
            checks.reject("projectId", "REQUIRED", "Choose a project.");
        }
        if (!linked && input.testCaseId() != null && input.requirementId() != null) {
            checks.reject("requirementId", "INVALID_VALUE", "The requirement comes from the test.");
        }
        if (linked && (input.projectId() != null || input.testCaseId() != null || input.requirementId() != null)) {
            checks.reject("resultId", "INVALID_VALUE", "The project and test come from the result.");
        }
        List<UUID> files = input.evidence() == null ? List.of() : input.evidence();
        if (files.size() > MOST_FILES) {
            checks.reject("evidence", "TOO_MANY", "Attach at most " + MOST_FILES + " files.");
        } else if (files.stream().anyMatch(Objects::isNull) || new HashSet<>(files).size() != files.size()) {
            checks.reject("evidence", "INVALID_VALUE", "Choose each file once.");
        } else if (!files.isEmpty() && !linked) {
            checks.reject("evidence", "INVALID_VALUE", "Only a bug with a linked result can have files.");
        }
        checks.done();

        Origin origin;
        if (linked) {
            var r = ended(user, input.resultId());
            Project project = projects.getWritable(user, r.projectId());
            if (results.filesOfRun(r.runId(), files) != files.size()) {
                checks.reject("evidence", "INVALID_VALUE", "Every file must come from the linked run.");
                checks.done();
            }
            origin = new Origin(project.id(), project.projectKey(), null, r.testCaseId(), r.testCaseVersionId(), r.runId(), r.id(), investigationId, BugDrafts.place(r));
        } else {
            Project project = projects.getWritable(user, input.projectId());
            if (input.testCaseId() != null && bugs.testInProject(project.id(), input.testCaseId()).isEmpty()) {
                checks.reject("testCaseId", "INVALID_VALUE", "Choose a test of this project.");
                checks.done();
            }
            if (input.requirementId() != null && !bugs.requirementInProject(project.id(), input.requirementId())) {
                checks.reject("requirementId", "INVALID_VALUE", "Choose a requirement of this project.");
                checks.done();
            }
            origin = new Origin(project.id(), project.projectKey(), input.requirementId(), input.testCaseId(), null, null, null, null, null);
        }
        UUID id = UUID.randomUUID();
        try {
            bugs.add(id, user.workspaceId(), user.id(), origin, content, files);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("ALREADY_REPORTED", "This investigation already has a bug report.");
        }
        Row row = bugs.find(user.workspaceId(), id).orElseThrow();
        Map<String, Object> after = new HashMap<>(Map.of("bug", row.displayKey(), "title", row.title(), "severity", row.severity(), "priority", row.priority(), "fromInvestigation", investigationId != null));
        if (row.assignee() != null) {
            after.put("assignee", row.assignee().displayName());
        }
        audit.record(user, origin.projectId(), "BUG", id, "BUG_CREATED", null, after);
        return bugs.detail(row, fixes.of(row));
    }

    private Content content(CurrentUser user, Checks checks, boolean linked, String title, String severity, String priority, String observed, String expected, List<String> steps, UUID assignee) {
        String cleanTitle = checks.line("title", title, 8, 180);
        Level s = checks.choice("severity", severity, Level.class);
        Level p = checks.choice("priority", priority, Level.class);
        String cleanObserved = checks.text("observedBehaviour", observed, 12, 4000);
        boolean none = !linked && (expected == null || expected.isBlank());
        String cleanExpected = none ? null : checks.text("expectedBehaviour", expected, 10, 4000);
        List<String> cleanSteps = new ArrayList<>();
        if (steps == null || steps.isEmpty()) {
            checks.reject("reproductionSteps", "REQUIRED", "Give at least one step.");
        } else if (steps.size() > MOST_STEPS) {
            checks.reject("reproductionSteps", "TOO_MANY", "Give at most " + MOST_STEPS + " steps.");
        } else {
            for (int i = 0; i < steps.size(); i++) {
                cleanSteps.add(checks.text("reproductionSteps[" + i + "]", steps.get(i), 1, 500));
            }
        }
        if (assignee != null && !people.isActiveMember(user.workspaceId(), assignee)) {
            checks.reject("assigneeId", "INVALID_VALUE", "Choose an active member of this workspace.");
        }
        return new Content(cleanTitle, s == null ? null : s.name(), p == null ? null : p.name(), cleanObserved, cleanExpected, cleanSteps, assignee);
    }

    private Row lock(CurrentUser user, UUID id, Long version) {
        Row row = bugs.lock(user.workspaceId(), id).orElseThrow(ApiException::notFound);
        projects.getWritable(user, row.project().id());
        if (version != null && row.version() != version) {
            throw ApiException.stale();
        }
        return row;
    }

    @Transactional(readOnly = true)
    Detail view(CurrentUser user, UUID id) {
        Row row = bugs.find(user.workspaceId(), id).orElseThrow(ApiException::notFound);
        return bugs.detail(row, fixes.of(row));
    }

    @Transactional
    Detail edit(CurrentUser user, UUID id, Edit input) {
        requireWriter(user);
        Detail before = view(user, id);
        Checks checks = new Checks();
        checks.version(input.version());
        boolean same = before.summary().assignee() != null && before.summary().assignee().id().equals(input.assigneeId());
        Content c = content(user, checks, before.resultId() != null, input.title(), input.severity(), input.priority(), input.observedBehaviour(), input.expectedBehaviour(), input.reproductionSteps(),
                same ? null : input.assigneeId());
        checks.done();
        Row row = lock(user, id, input.version());
        if (row.status().equals(Status.CLOSED.name())) {
            throw ApiException.conflict("INVALID_TRANSITION", "Reopen this bug before you change it.");
        }
        Content content = same ? new Content(c.title(), c.severity(), c.priority(), c.observed(), c.expected(), c.steps(), input.assigneeId()) : c;
        bugs.change(id, content);
        Detail after = view(user, id);
        Map<String, Object> was = new HashMap<>();
        Map<String, Object> is = new HashMap<>();
        differ(was, is, "title", row.title(), content.title());
        differ(was, is, "severity", row.severity(), content.severity());
        differ(was, is, "priority", row.priority(), content.priority());
        differ(was, is, "assignee", name(row), name(after.summary()));
        var texts = new ArrayList<String>();
        if (!Objects.equals(before.observedBehaviour(), content.observed())) {
            texts.add("observedBehaviour");
        }
        if (!Objects.equals(before.expectedBehaviour(), content.expected())) {
            texts.add("expectedBehaviour");
        }
        if (!before.reproductionSteps().equals(content.steps())) {
            texts.add("reproductionSteps");
        }
        if (!texts.isEmpty()) {
            is.put("changedTexts", texts);
        }
        if (!is.isEmpty()) {
            was.put("bug", row.displayKey());
            is.put("bug", row.displayKey());
            audit.record(user, row.project().id(), "BUG", id, "BUG_UPDATED", was, is);
        }
        return after;
    }

    private static String name(Row row) {
        return row.assignee() == null ? "Nobody" : row.assignee().displayName();
    }

    private static void differ(Map<String, Object> was, Map<String, Object> is, String field, String before, String after) {
        if (!Objects.equals(before, after)) {
            was.put(field, before);
            is.put(field, after);
        }
    }

    @Transactional
    Detail move(CurrentUser user, UUID id, Move input) {
        requireWriter(user);
        Checks checks = new Checks();
        checks.version(input.version());
        Status to = checks.choice("status", input.status(), Status.class);
        String note = checks.text("note", input.note(), 0, 1000);
        checks.done();
        Row row = lock(user, id, input.version());
        Status from = Status.valueOf(row.status());
        boolean override = to == Status.CLOSED && (from == Status.OPEN || from == Status.IN_PROGRESS);
        boolean allowed = switch (to) {
            case OPEN -> from != Status.OPEN;
            case IN_PROGRESS -> from == Status.OPEN;
            case RESOLVED -> from == Status.IN_PROGRESS;
            case CLOSED -> from == Status.RESOLVED || override && user.role() == Role.ADMIN;
        };
        if (!allowed) {
            throw ApiException.conflict("INVALID_TRANSITION", override ? "Only a resolved bug can be closed. An administrator can close it earlier with a reason."
                    : "A bug cannot go from " + from + " to " + to + ".");
        }
        boolean needsNote = override || to == Status.RESOLVED || to == Status.OPEN && from != Status.IN_PROGRESS;
        if (needsNote && note.codePointCount(0, note.length()) < 10) {
            checks.reject("note", note.isEmpty() ? "REQUIRED" : "TOO_SHORT", "Say why, in at least 10 characters.");
            checks.done();
        }
        bugs.move(row, to, user.id(), note.isEmpty() ? null : note);
        Map<String, Object> after = new HashMap<>(Map.of("bug", row.displayKey(), "status", to.name()));
        if (to == Status.CLOSED) {
            after.put("fixVerified", "VERIFIED".equals(row.fixDecision()));
        }
        if (override) {
            after.put("override", true);
        }
        if (!note.isEmpty()) {
            after.put("note", note);
        }
        audit.record(user, row.project().id(), "BUG", id, "BUG_STATUS_CHANGED", Map.of("bug", row.displayKey(), "status", from.name()), after);
        return view(user, id);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Instant resolvedForCheck(CurrentUser user, UUID id) {
        requireWriter(user);
        Row row = lock(user, id, null);
        if (!row.status().equals(Status.RESOLVED.name())) {
            throw ApiException.conflict("BUG_NOT_RESOLVED", "Mark the bug as resolved first. Then its fix can be checked.");
        }
        if (fixes.of(row).checks().stream().anyMatch(c -> c.current() && c.evidence() == null)) {
            throw ApiException.conflict("CHECK_RUNNING", "A run for this fix is already going on. Wait for it or cancel it.");
        }
        return fixes.resolvedAt(id);
    }

    @Transactional
    Detail decideFix(CurrentUser user, UUID id, FixDecision input) {
        requireWriter(user);
        Checks checks = new Checks();
        checks.version(input.version());
        if (input.runId() == null) {
            checks.reject("runId", "REQUIRED", "Name the regression run.");
        }
        var outcome = checks.choice("outcome", input.outcome(), FixChecks.Outcome.class);
        String note = checks.text("note", input.note(), outcome == null || outcome == FixChecks.Outcome.VERIFIED ? 0 : 10, 900);
        checks.done();
        Row row = lock(user, id, input.version());
        var check = fixes.of(row).checks().stream().filter(c -> c.run().id().equals(input.runId())).findFirst().orElseThrow(ApiException::notFound);
        if (!row.status().equals(Status.RESOLVED.name()) || !check.current()) {
            throw ApiException.conflict("INVALID_TRANSITION", "This run does not check the current fix of the bug.");
        }
        if (check.decision() != null) {
            throw ApiException.conflict("ALREADY_DECIDED", "Somebody has already decided about this run.");
        }
        if (check.evidence() == null) {
            throw ApiException.conflict("INVALID_TRANSITION", "This run has not ended yet.");
        }
        if (outcome == FixChecks.Outcome.VERIFIED && check.evidence() != FixChecks.Evidence.PASSED) {
            throw ApiException.conflict("FIX_NOT_PROVEN", "Only a run in which every test passed at the first try can verify a fix.");
        }
        fixes.decide(id, check, outcome, note.isEmpty() ? null : note, user.id());
        Map<String, Object> after = new HashMap<>(Map.of("bug", row.displayKey(), "run", check.run().displayKey(), "results", check.evidence().name(), "outcome", outcome.name()));
        if (!note.isEmpty()) {
            after.put("note", note);
        }
        audit.record(user, row.project().id(), "BUG", id, "BUG_FIX_DECIDED", null, after);
        if (outcome == FixChecks.Outcome.FAILED) {
            String why = "The fix failed in " + check.run().displayKey() + ": " + note;
            bugs.move(row, Status.OPEN, user.id(), why);
            audit.record(user, row.project().id(), "BUG", id, "BUG_STATUS_CHANGED", Map.of("bug", row.displayKey(), "status", row.status()),
                    Map.of("bug", row.displayKey(), "status", Status.OPEN.name(), "note", why));
        } else {
            bugs.touch(id);
        }
        return view(user, id);
    }

    @Transactional
    Detail note(CurrentUser user, UUID id, NoteInput input) {
        requireWriter(user);
        Checks checks = new Checks();
        String text = checks.text("text", input.text(), 1, 2000);
        checks.done();
        Row row = lock(user, id, null);
        bugs.note(id, user.id(), text);
        audit.record(user, row.project().id(), "BUG", id, "BUG_NOTE_ADDED", null, Map.of("bug", row.displayKey()));
        return view(user, id);
    }

    @Transactional(readOnly = true)
    Page list(CurrentUser user, Query query, Integer page, Integer size) {
        Checks checks = new Checks();
        var window = Paging.Window.of(checks, page, size);
        ZoneId zone = ZoneId.of(workspaces.view(user).timezone());
        String q = blank(query.q()) ? null : checks.text("q", query.q(), 0, 200);
        Status status = blank(query.status()) ? null : checks.choice("status", query.status(), Status.class);
        Level severity = blank(query.severity()) ? null : checks.choice("severity", query.severity(), Level.class);
        Level priority = blank(query.priority()) ? null : checks.choice("priority", query.priority(), Level.class);
        var from = checks.day("from", query.from());
        var to = checks.day("to", query.to());
        checks.done();
        Filter filter = new Filter(q, status == null ? null : status.name(), severity == null ? null : severity.name(), priority == null ? null : priority.name(), query.assigneeId(), query.projectId(),
                from == null ? null : from.atStartOfDay(zone).toInstant(), to == null ? null : to.plusDays(1).atStartOfDay(zone).toInstant());
        long total = bugs.count(user.workspaceId(), filter);
        return new Page(bugs.list(user.workspaceId(), filter, window), window.page(), window.size(), total, window.pages(total), bugs.counts(user.workspaceId(), filter),
                people.activeMembers(user.workspaceId()));
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
