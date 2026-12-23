package com.releaseguard.core.regression;

import static org.assertj.core.api.Assertions.assertThat;

import com.releaseguard.core.regression.Ranking.Candidate;
import com.releaseguard.core.regression.Ranking.Ref;
import com.releaseguard.core.regression.Ranking.Source;
import com.releaseguard.core.regression.Ranking.SourceType;
import com.releaseguard.core.regression.Ranking.Stability;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RankingTest {

    private static final UUID QA = UUID.randomUUID();
    private static final Ref CART = new Ref(UUID.randomUUID(), "SHOP-REQ-001");
    private static final Ref LOGIN = new Ref(UUID.randomUUID(), "SHOP-REQ-002");

    private static final class Given {
        final UUID id = UUID.randomUUID();
        final String key;
        String priority = "HIGH";
        String status = "APPROVED";
        boolean approved = true;
        UUID place = QA;
        Ref requirement = CART;
        int revision = 1;
        int current = 1;
        Map<String, String> criteria = Map.of();
        Set<String> tags = Set.of();
        String incident;
        String fixRun;
        int newest = 1;
        boolean unstable;

        Given(String key) {
            this.key = key;
        }

        Candidate make() {
            return new Candidate(id, UUID.randomUUID(), key, "Title", 1, newest, priority, "FUNCTIONAL", status, approved, place, place == QA ? "QA" : "STAGING", requirement, revision, current, criteria, tags,
                    incident, fixRun, null, new Stability(0, 0, 0), unstable);
        }
    }

    private static Source bug(UUID test, String... covered) {
        return new Source(SourceType.BUG, UUID.randomUUID(), "SHOP-BUG-001", "Bug", "RESOLVED", UUID.randomUUID(), test, CART, 1, Map.of("AC-01", "one", "AC-02", "two"), Set.of(covered), Set.of("checkout"),
                UUID.randomUUID(), QA);
    }

    private static List<String> found(Source source, Given... tests) {
        return Ranking.rank(source, List.of(tests).stream().map(Given::make).toList(), QA).items().stream()
                .map(i -> i.displayKey() + " " + i.reasons().stream().map(r -> r.code().name()).toList() + (i.suggested() ? " suggested" : "") + (i.blocked() == null ? "" : " " + i.blocked().code())).toList();
    }

    @Test
    void closerTestsComeFirstAndEveryOneHasAReason() {
        var linked = new Given("T-9");
        linked.criteria = Map.of("AC-01", "one");
        linked.priority = "LOW";
        var criterion = new Given("T-2");
        criterion.criteria = Map.of("AC-01", "one", "AC-02", "two");
        var requirement = new Given("T-3");
        requirement.criteria = Map.of("AC-02", "two");
        requirement.priority = "LOW";
        var urgent = new Given("T-4");
        urgent.priority = "CRITICAL";
        var tag = new Given("T-5");
        tag.requirement = LOGIN;
        tag.tags = Set.of("checkout", "other");
        var incident = new Given("T-6");
        incident.requirement = null;
        incident.incident = "SHOP-RUN-001";
        var fix = new Given("T-7");
        fix.requirement = null;
        fix.fixRun = "SHOP-RUN-002";
        var nothing = new Given("T-8");
        nothing.requirement = LOGIN;
        nothing.tags = Set.of("login");
        var source = bug(linked.id, "AC-01");
        assertThat(found(source, nothing, incident, tag, requirement, urgent, criterion, fix, linked)).containsExactly("T-9 [LINKED_TEST] suggested", "T-7 [FAILED_FIX_CHECK] suggested",
                "T-2 [SAME_CRITERION] suggested", "T-4 [SAME_REQUIREMENT]", "T-3 [SAME_REQUIREMENT]", "T-5 [SHARED_TAG]", "T-6 [SAME_INCIDENT]");
        var ranked = Ranking.rank(source, List.of(nothing.make(), criterion.make()), QA);
        assertThat(ranked.unrelatedApproved()).isEqualTo(1);
        assertThat(ranked.items().getFirst().reasons().getFirst().text()).isEqualTo("It checks the same criterion of SHOP-REQ-001: AC-01.");
    }

    @Test
    void aTestThatCannotRunHereIsShownButNeverSuggested() {
        var elsewhere = new Given("T-1");
        elsewhere.criteria = Map.of("AC-01", "one");
        elsewhere.place = UUID.randomUUID();
        var waiting = new Given("T-2");
        waiting.criteria = Map.of("AC-01", "one");
        waiting.approved = false;
        waiting.status = "NEEDS_REVIEW";
        var rejected = new Given("T-3");
        rejected.approved = false;
        rejected.status = "REJECTED";
        var archived = new Given("T-4");
        archived.status = "ARCHIVED";
        assertThat(found(bug(null, "AC-01"), elsewhere, waiting, rejected, archived)).containsExactly("T-1 [SAME_CRITERION] WRONG_ENVIRONMENT", "T-2 [SAME_CRITERION] NOT_APPROVED");
        assertThat(found(bug(archived.id), archived)).containsExactly("T-4 [LINKED_TEST] ARCHIVED");
    }

    @Test
    void aChangedRequirementNamesTheCriteriaThatChanged() {
        var source = new Source(SourceType.REQUIREMENT, CART.id(), CART.displayKey(), "Cart", "DRAFT", UUID.randomUUID(), null, CART, 3, Map.of("AC-01", "one", "AC-02", "new words"), Set.of(), Set.of(), null, null);
        var same = new Given("T-1");
        same.criteria = Map.of("AC-01", "one");
        same.current = 3;
        var changed = new Given("T-2");
        changed.criteria = Map.of("AC-02", "two", "AC-03", "gone");
        changed.current = 3;
        assertThat(found(source, same, changed)).containsExactly("T-2 [CRITERION_CHANGED, SAME_REQUIREMENT] suggested", "T-1 [SAME_REQUIREMENT] suggested");
        var item = Ranking.rank(source, List.of(changed.make()), QA).items().getFirst();
        assertThat(item.reasons().getFirst().text()).isEqualTo("It checks AC-02, AC-03 (removed), which changed after revision 1.");
        assertThat(item.warnings()).extracting(Ranking.Remark::code).containsExactly("OLDER_REVISION");
    }

    @Test
    void unstableTestsAreMarkedAndNotLeftOut() {
        var test = new Given("T-1");
        test.unstable = true;
        test.newest = 2;
        var item = Ranking.rank(bug(test.id), List.of(test.make()), QA).items().getFirst();
        assertThat(item.suggested()).isTrue();
        assertThat(item.warnings()).extracting(Ranking.Remark::code).containsExactly("NEWER_DRAFT", "UNSTABLE");
    }

    @Test
    void withoutARequirementNothingIsGuessed() {
        var source = new Source(SourceType.BUG, UUID.randomUUID(), "B", "Bug", "OPEN", UUID.randomUUID(), null, null, 0, Map.of(), Set.of(), Set.of(), null, null);
        var test = new Given("T-1");
        test.requirement = null;
        assertThat(found(source, test, new Given("T-2"))).isEmpty();
    }
}
