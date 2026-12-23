package com.releaseguard.core.bug;

import static org.assertj.core.api.Assertions.assertThat;

import com.releaseguard.core.bug.FixChecks.Check;
import com.releaseguard.core.bug.FixChecks.Decision;
import com.releaseguard.core.bug.FixChecks.Evidence;
import com.releaseguard.core.bug.FixChecks.Facts;
import com.releaseguard.core.bug.FixChecks.Outcome;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FixChecksTest {

    @ParameterizedTest
    @CsvSource({"PASSED, 2, 2, 0, 0, true, false, PASSED, []", "PASSED, 2, 2, 0, 0, true, true, PASSED, [SAME_BUILD]", "PASSED, 2, 2, 0, 1, true, false, INCONCLUSIVE, [PASSED_ON_RETRY]",
            "PASSED, 2, 2, 0, 0, false, false, INCONCLUSIVE, [LINKED_TEST_MISSING]", "FAILED, 2, 1, 1, 0, true, false, FAILED, [TESTS_FAILED]", "ERROR, 2, 1, 0, 0, true, false, INCONCLUSIVE, [NOT_COMPLETE]",
            "CANCELLED, 1, 0, 0, 0, true, false, INCONCLUSIVE, [NOT_COMPLETE]", "CANCELLED, 1, 1, 0, 0, true, false, INCONCLUSIVE, [NOT_COMPLETE]", "TIMED_OUT, 2, 1, 1, 0, true, false, FAILED, '[TESTS_FAILED, NOT_COMPLETE]'",
            "RUNNING, 2, 1, 1, 0, true, false, , []", "QUEUED, 2, 0, 0, 0, false, true, , []"})
    void onlyACompletePassAtTheFirstTryIsAPass(String status, int total, int passed, int failed, int retried, boolean linked, boolean sameBuild, Evidence evidence, String findings) {
        var facts = new Facts(status, total, passed, failed, retried, linked, sameBuild);
        assertThat(facts.evidence()).isEqualTo(evidence);
        assertThat(facts.findings()).hasToString(findings);
    }

    private static Check check(boolean current, Evidence evidence, Outcome outcome) {
        return new Check(null, "QA", "Ann", Instant.now(), current, 1, 1, evidence, List.of(), outcome == null ? null : new Decision(outcome, null, "Ann", Instant.now()));
    }

    @Test
    void theStateFollowsTheNewestRunOfTheCurrentFix() {
        assertThat(FixChecks.state("OPEN", List.of())).hasToString("NOT_RESOLVED");
        assertThat(FixChecks.state("OPEN", List.of(check(false, Evidence.FAILED, Outcome.FAILED)))).hasToString("FAILED");
        assertThat(FixChecks.state("RESOLVED", List.of(check(false, Evidence.FAILED, Outcome.FAILED)))).hasToString("NOT_CHECKED");
        assertThat(FixChecks.state("RESOLVED", List.of(check(true, null, null)))).hasToString("CHECKING");
        assertThat(FixChecks.state("RESOLVED", List.of(check(true, Evidence.PASSED, null), check(true, Evidence.INCONCLUSIVE, Outcome.UNRESOLVED)))).hasToString("DECISION_NEEDED");
        assertThat(FixChecks.state("RESOLVED", List.of(check(true, Evidence.PASSED, Outcome.VERIFIED)))).hasToString("VERIFIED");
        assertThat(FixChecks.state("CLOSED", List.of(check(true, Evidence.PASSED, null)))).hasToString("NOT_CHECKED");
        assertThat(FixChecks.state("CLOSED", List.of(check(true, Evidence.PASSED, Outcome.VERIFIED)))).hasToString("VERIFIED");
    }
}
