package com.releaseguard.core.generation;

import com.releaseguard.core.ai.GenerationPromptAssembler;
import com.releaseguard.core.ai.LlmGateway;
import com.releaseguard.core.ai.LlmSettings;
import com.releaseguard.core.audit.AuditService;
import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.auth.Role;
import com.releaseguard.core.common.ApiException;
import com.releaseguard.core.common.Checks;
import com.releaseguard.core.common.CorrelationIdFilter;
import com.releaseguard.core.discovery.ElementCatalog;
import com.releaseguard.core.environment.EnvironmentService;
import com.releaseguard.core.generation.Jobs.Refused;
import com.releaseguard.core.generation.Jobs.Task;
import com.releaseguard.core.requirement.RequirementHints;
import com.releaseguard.core.requirement.RequirementStatus;
import com.releaseguard.core.requirement.Requirements;
import com.releaseguard.core.testcase.Content;
import com.releaseguard.core.testcase.TestCaseService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class GenerationService {

    record Input(Integer requirementVersion, UUID snapshotId, List<String> focus, String scenarioCount, String additionalGuidance) {
    }

    record Started(UUID generationJobId, String status, String statusUrl) {
    }

    record Generator(String provider, String model, boolean simulated) {
    }

    record Coverage(UUID requirementId, int revision, List<?> criteria, List<?> tests, List<Jobs.View> generations, Generator generator,
                    List<RequirementHints.Hint> hints) {
    }

    static final Map<String, int[]> COUNTS = Map.of("3_TO_5", new int[] {3, 5}, "5_TO_8", new int[] {5, 8}, "8_TO_12", new int[] {8, 12});
    private static final List<String> FOCUS = List.of("FUNCTIONAL", "NEGATIVE", "EDGE");

    private final Jobs jobs;
    private final Requirements requirements;
    private final ElementCatalog elements;
    private final EnvironmentService environments;
    private final TestCaseService testCases;
    private final LlmGateway ai;
    private final LlmSettings settings;
    private final AuditService audit;

    GenerationService(Jobs jobs, Requirements requirements, ElementCatalog elements, EnvironmentService environments, TestCaseService testCases,
                      LlmGateway ai, LlmSettings settings, AuditService audit) {
        this.jobs = jobs;
        this.requirements = requirements;
        this.elements = elements;
        this.environments = environments;
        this.testCases = testCases;
        this.ai = ai;
        this.settings = settings;
        this.audit = audit;
    }

    private static void requireWriter(CurrentUser user) {
        user.require(Role.ADMIN, Role.QA_LEAD, Role.QA_ENGINEER);
    }

    @Transactional
    Started start(CurrentUser user, UUID requirementId, Input input) {
        requireWriter(user);
        var requirement = requirements.lock(user, requirementId);
        Checks checks = new Checks();
        List<String> focus = input.focus() == null ? List.of() : FOCUS.stream().filter(input.focus()::contains).toList();
        if (focus.isEmpty() || focus.size() != input.focus().size()) {
            checks.reject("focus", "INVALID_VALUE", "Choose at least one of functional, negative and edge.");
        }
        String count = input.scenarioCount() == null ? "5_TO_8" : input.scenarioCount();
        if (!COUNTS.containsKey(count)) {
            checks.reject("scenarioCount", "INVALID_VALUE", "Choose one of the listed values.");
        }
        String guidance = checks.text("additionalGuidance", input.additionalGuidance(), 0, 1500);
        if (input.requirementVersion() == null) {
            checks.reject("requirementVersion", "REQUIRED", "Send the revision you read.");
        }
        var snapshot = input.snapshotId() == null ? null : elements.snapshot(user, input.snapshotId()).orElse(null);
        var target = snapshot == null ? null : environments.target(user, snapshot.environmentId());
        if (target == null || !target.projectId().equals(requirement.projectId())) {
            checks.reject("snapshotId", "REQUIRED", "Choose an environment of this project whose pages have been discovered.");
        } else if (!snapshot.finished() || target.disabled()) {
            checks.reject("snapshotId", "INVALID_VALUE", "The environment must be active and its discovery finished.");
        }
        checks.done();
        if (requirement.revision() != input.requirementVersion()) {
            throw ApiException.conflict("REQUIREMENT_CHANGED", "This requirement was revised since you opened it. Reload it first.");
        }
        if (requirement.status() == RequirementStatus.DRAFT) {
            throw ApiException.conflict("REQUIREMENT_NOT_READY", "Mark the requirement ready first.");
        }
        if (requirements.criteria(requirement.versionId()).isEmpty()) {
            throw ApiException.conflict("NO_CRITERIA", "Add at least one acceptance criterion first.");
        }
        hints(requirement).stream().filter(RequirementHints.Hint::blocking).findFirst().ifPresent(h -> {
            throw ApiException.conflict("REQUIREMENT_INCOMPLETE", "In " + h.at() + ": " + h.message());
        });
        long[] recent = jobs.recent(user);
        if (recent[0] >= settings.userHourlyLimit() || recent[1] >= settings.workspaceDailyLimit()) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "GENERATION_LIMIT", recent[0] >= settings.userHourlyLimit()
                    ? "You can ask for " + settings.userHourlyLimit() + " generations per hour. Try again later."
                    : "This workspace can ask for " + settings.workspaceDailyLimit() + " generations per day. Try again tomorrow.");
        }
        UUID id = UUID.randomUUID();
        try {
            jobs.add(id, user, requirementId, requirement.revision(), snapshot.id(), ai, GenerationPromptAssembler.VERSION, focus, count, guidance,
                    UUID.fromString(MDC.get(CorrelationIdFilter.KEY)));
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("ALREADY_RUNNING", "Tests are already being generated for this requirement. Wait for them, or cancel.");
        }
        audit.record(user, requirement.projectId(), "REQUIREMENT", requirementId, "TESTS_REQUESTED", null,
                Map.of("revision", requirement.revision(), "provider", ai.provider(), "model", ai.model(), "simulated", ai.simulated()));
        return new Started(id, "QUEUED", "/api/v1/generation-jobs/" + id);
    }

    @Transactional(readOnly = true)
    Jobs.View view(CurrentUser user, UUID id) {
        return jobs.find(user.workspaceId(), id).orElseThrow(ApiException::notFound);
    }

    @Transactional
    Jobs.View cancel(CurrentUser user, UUID id) {
        requireWriter(user);
        Jobs.View job = view(user, id);
        if (!jobs.finish(id, "CANCELLED", null, List.of())) {
            throw ApiException.conflict("INVALID_TRANSITION", "This generation has already ended.");
        }
        audit.record(user, requirements.get(user, job.requirementId()).projectId(), "REQUIREMENT", job.requirementId(), "GENERATION_CANCELLED", null,
                Map.of("revision", job.requirementRevision()));
        return view(user, id);
    }

    @Transactional(readOnly = true)
    Coverage coverage(CurrentUser user, UUID requirementId) {
        var requirement = requirements.get(user, requirementId);
        return new Coverage(requirementId, requirement.revision(), testCases.coverage(requirement.versionId()), testCases.ofRequirement(user, requirementId),
                jobs.latest(user.workspaceId(), requirementId), new Generator(ai.provider(), ai.model(), ai.simulated()), hints(requirement));
    }

    private List<RequirementHints.Hint> hints(Requirements.Current requirement) {
        return RequirementHints.find(requirement.title(), requirement.description(), requirements.criteria(requirement.versionId()));
    }

    int[] range(Task task) {
        int[] asked = COUNTS.get(task.scenarioCount());
        return settings.range(asked[0], asked[1]);
    }

    @Transactional
    public void save(Task task, List<Content> proposals) {
        CurrentUser user = task.requester();
        var requirement = requirements.lock(user, task.requirementId());
        if (!jobs.lockRunning(task.id())) {
            return;
        }
        if (requirement.revision() != task.requirementVersion()) {
            jobs.finish(task.id(), "FAILED", "REQUIREMENT_CHANGED", List.of());
            return;
        }
        var criteria = requirements.criteria(requirement.versionId());
        var target = environments.target(user, elements.snapshot(user, task.snapshotId()).orElseThrow().environmentId());
        int most = range(task)[1];
        int made = 0;
        List<Refused> refused = new ArrayList<>();
        for (Content proposal : proposals) {
            var result = made >= most ? new TestCaseService.Proposal(null, "TOO_MANY")
                    : testCases.propose(user, task.id(), requirement, criteria, target, proposal);
            if (result.refused() == null) {
                made++;
            } else {
                refused.add(new Refused(proposal.title(), result.refused()));
            }
        }
        boolean usable = made > 0 || refused.stream().allMatch(r -> r.reason().equals("DUPLICATE"));
        if (made > 0) {
            requirements.testsGenerated(user, requirement);
        }
        jobs.finish(task.id(), usable ? "SUCCEEDED" : "FAILED", usable ? null : "NO_USABLE_TESTS", refused);
        audit.record(user, requirement.projectId(), "REQUIREMENT", requirement.id(), "TESTS_GENERATED", null,
                Map.of("revision", requirement.revision(), "saved", made, "refused", refused.size(), "simulated", ai.simulated()));
    }
}
