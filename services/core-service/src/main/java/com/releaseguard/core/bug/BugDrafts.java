package com.releaseguard.core.bug;

import com.releaseguard.core.run.FailedResults;
import com.releaseguard.core.run.FailedResults.Result;
import com.releaseguard.core.run.FailedResults.Step;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

@Component
class BugDrafts {

    record Draft(UUID resultId, Bugs.ProjectRef project, Bugs.Ref run, Bugs.TestRef test, String title, String observedBehaviour, String expectedBehaviour, List<String> reproductionSteps,
                 Bugs.Place place, List<Bugs.File> evidence) {
    }

    private final FailedResults results;

    BugDrafts(FailedResults results) {
        this.results = results;
    }

    static Bugs.Place place(Result r) {
        return new Bugs.Place(r.environment(), r.browser(), r.buildLabel(), r.environmentVersion());
    }

    Draft from(UUID workspace, Result r, Bugs.ProjectRef project) {
        var tries = results.tries(workspace, r.id());
        int last = tries.isEmpty() ? 0 : tries.getLast().number();
        var steps = results.steps(r.id()).stream().filter(s -> s.attempt() == last && !s.status().equals("SKIPPED")).toList();
        Step failed = steps.stream().filter(s -> !s.status().equals("PASSED")).findFirst().orElse(null);
        String observed = failed == null ? "The result of the test was " + r.status() + ". " + text(r.failureSummary())
                : "Step %s did not pass. %s%s".formatted(failed.key(), text(failed.message()), failed.actual() == null ? "" : " Observed: " + failed.actual());
        String expected = failed == null || failed.expected() == null ? r.objective() : told(failed) + ". Objective of the test: " + r.objective();
        List<String> told = steps.isEmpty() ? List.of("Run the approved test " + r.testKey() + ", version " + r.versionNumber() + ".")
                : Stream.concat(steps.stream().limit(29).map(BugDrafts::told), steps.size() > 29 ? Stream.of("Go on as in the approved test " + r.testKey() + ", version " + r.versionNumber() + ".") : Stream.empty())
                        .map(s -> cut(s, 500)).toList();
        var files = tries.reversed().stream().flatMap(t -> t.files().stream()).filter(f -> f.state().equals("STORED"))
                .map(f -> new Bugs.File(f.id(), f.type(), f.fileName(), f.stepKey())).toList();
        return new Draft(r.id(), project, new Bugs.Ref(r.runId(), r.runKey()), new Bugs.TestRef(r.testCaseId(), r.testKey(), r.title(), r.versionNumber()), cut(r.title() + " does not pass", 180),
                cut(observed.strip(), 4000), cut(expected, 4000), told, place(r), files);
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }

    private static String cut(String text, int longest) {
        return text.codePointCount(0, text.length()) <= longest ? text : text.substring(0, text.offsetByCodePoints(0, longest - 1)) + "…";
    }

    static String told(Step s) {
        String where = s.locator() == null ? "the page" : s.locator();
        String what = text(s.expected());
        return switch (s.action()) {
            case "NAVIGATE" -> what.replaceFirst("^Opens", "Open");
            case "CLICK" -> "Click " + where;
            case "FILL" -> "Fill in " + where + what.replaceFirst("^Gets", " with");
            case "SELECT_OPTION" -> "Choose " + what.replaceFirst("^Selects ", "") + " in " + where;
            case "CHECK" -> "Tick " + where;
            case "UNCHECK" -> "Remove the tick from " + where;
            case "SCREENSHOT" -> what.isEmpty() ? "Take a picture" : what.replaceFirst("^Takes", "Take");
            case "WAIT_FOR_VISIBLE" -> "Wait until this is visible: " + where;
            case "ASSERT_URL_PATH" -> "Check the address. Expected: " + what;
            default -> "Check " + where + ". Expected: " + what;
        };
    }
}
