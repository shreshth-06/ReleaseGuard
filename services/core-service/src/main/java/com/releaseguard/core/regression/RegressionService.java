package com.releaseguard.core.regression;

import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.bug.BugService;
import com.releaseguard.core.common.ApiError.FieldViolation;
import com.releaseguard.core.common.ApiException;
import com.releaseguard.core.common.Checks;
import com.releaseguard.core.regression.Ranking.Recommendation;
import com.releaseguard.core.regression.Ranking.Source;
import com.releaseguard.core.regression.Ranking.SourceType;
import com.releaseguard.core.regression.Related.Place;
import com.releaseguard.core.run.RunService;
import com.releaseguard.core.run.RunService.Accepted;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RegressionService {

    record SourceView(SourceType type, UUID id, String displayKey, String title, String status) {
    }

    record View(SourceView source, Related.ProjectRef project, Place environment, List<Place> environments, List<Recommendation> items, int unrelatedApproved) {
    }

    record Input(UUID bugId, UUID requirementId, UUID testCaseId, UUID environmentId, List<UUID> testCaseVersionIds, Integer retryCount, String runNote) {
    }

    private record Given(SourceType type, UUID id) {
    }

    private final Related related;
    private final RunService runs;
    private final BugService bugs;

    RegressionService(Related related, RunService runs, BugService bugs) {
        this.related = related;
        this.runs = runs;
        this.bugs = bugs;
    }

    private static Given given(Checks checks, UUID bug, UUID requirement, UUID test) {
        List<Given> all = new ArrayList<>();
        if (bug != null) {
            all.add(new Given(SourceType.BUG, bug));
        }
        if (requirement != null) {
            all.add(new Given(SourceType.REQUIREMENT, requirement));
        }
        if (test != null) {
            all.add(new Given(SourceType.TEST_CASE, test));
        }
        if (all.size() != 1) {
            checks.reject("source", all.isEmpty() ? "REQUIRED" : "INVALID_VALUE", "Choose one bug, one requirement or one test.");
            return null;
        }
        return all.getFirst();
    }

    @Transactional(readOnly = true)
    View recommend(CurrentUser user, UUID bug, UUID requirement, UUID test, UUID environmentId) {
        Checks checks = new Checks();
        Given given = given(checks, bug, requirement, test);
        checks.done();
        return recommend(related.source(user, given.type(), given.id()), environmentId);
    }

    private View recommend(Source source, UUID environmentId) {
        var places = related.places(source.projectId());
        UUID wanted = environmentId != null ? environmentId : source.environmentId() != null ? source.environmentId()
                : source.requirement() == null ? null : related.placeOfTests(source.requirement().id()).orElse(null);
        Place place = wanted == null ? places.getFirst() : places.stream().filter(p -> p.id().equals(wanted)).findFirst().orElseThrow(ApiException::notFound);
        var ranked = Ranking.rank(source, related.candidates(source, place.id()), place.id());
        return new View(new SourceView(source.type(), source.id(), source.displayKey(), source.title(), source.status()), related.project(source.projectId()), place, places, ranked.items(), ranked.unrelatedApproved());
    }

    @Transactional
    Accepted start(CurrentUser user, String key, Input input) {
        Accepted before = runs.repeated(user, key, input);
        if (before != null) {
            return before;
        }
        Checks checks = new Checks();
        Given given = given(checks, input.bugId(), input.requirementId(), input.testCaseId());
        if (input.environmentId() == null) {
            checks.reject("environmentId", "REQUIRED", "Choose an environment.");
        }
        RunService.checkChoice(checks, input.testCaseVersionIds());
        int retries = checks.number("retryCount", input.retryCount() == null ? 0 : input.retryCount(), 0, 2);
        String note = checks.text("runNote", input.runNote(), 0, 500);
        checks.done();
        Source source = related.source(user, given.type(), given.id());
        Instant resolved = given.type() == SourceType.BUG ? bugs.resolvedForCheck(user, source.id()) : null;

        Map<UUID, Recommendation> known = recommend(source, input.environmentId()).items().stream().collect(Collectors.toMap(Recommendation::versionId, Function.identity()));
        List<FieldViolation> wrong = new ArrayList<>();
        Map<String, Object> reasons = new LinkedHashMap<>();
        for (int i = 0; i < input.testCaseVersionIds().size(); i++) {
            UUID version = input.testCaseVersionIds().get(i);
            var item = known.get(version);
            if (item == null) {
                wrong.add(new FieldViolation("testCaseVersionIds[" + i + "]", "NOT_RECOMMENDED", "This version is not among the recommended ones. Load the list again."));
            } else if (item.blocked() != null) {
                wrong.add(new FieldViolation("testCaseVersionIds[" + i + "]", item.blocked().code(), item.displayKey() + ": " + item.blocked().message()));
            } else {
                reasons.put(version.toString(), item.reasons());
            }
        }
        if (!wrong.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "TEST_NOT_RUNNABLE", "Some of these tests cannot run.", wrong);
        }
        Accepted run = runs.startRegression(user, key, input, source.projectId(), input.environmentId(), input.testCaseVersionIds(), retries, note, source.displayKey());
        related.add(run.runId(), user.workspaceId(), source, resolved, reasons);
        return run;
    }
}
