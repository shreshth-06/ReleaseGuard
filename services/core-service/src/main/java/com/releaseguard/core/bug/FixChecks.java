package com.releaseguard.core.bug;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class FixChecks {

    enum Evidence { PASSED, FAILED, INCONCLUSIVE }

    enum Outcome { VERIFIED, FAILED, UNRESOLVED }

    enum Finding { TESTS_FAILED, NOT_COMPLETE, PASSED_ON_RETRY, LINKED_TEST_MISSING, SAME_BUILD }

    enum State { NOT_RESOLVED, NOT_CHECKED, CHECKING, DECISION_NEEDED, VERIFIED, FAILED, UNRESOLVED }

    record RunRef(UUID id, String displayKey, String status) {
    }

    record Decision(Outcome outcome, String note, String by, Instant at) {
    }

    record Check(RunRef run, String environment, String startedBy, Instant startedAt, boolean current, int passed, int total, Evidence evidence, List<Finding> findings, Decision decision) {
    }

    record Fix(State state, List<Check> checks) {
    }

    record Facts(String status, int total, int passed, int failed, int retried, boolean linked, boolean sameBuild) {
        boolean ended() {
            return !status.equals("QUEUED") && !status.equals("RUNNING");
        }

        List<Finding> findings() {
            List<Finding> found = new ArrayList<>();
            if (!ended()) {
                return found;
            }
            if (failed > 0) {
                found.add(Finding.TESTS_FAILED);
            }
            if (!status.equals("PASSED") && !status.equals("FAILED") || passed + failed < total) {
                found.add(Finding.NOT_COMPLETE);
            }
            if (retried > 0) {
                found.add(Finding.PASSED_ON_RETRY);
            }
            if (!linked) {
                found.add(Finding.LINKED_TEST_MISSING);
            }
            if (sameBuild) {
                found.add(Finding.SAME_BUILD);
            }
            return found;
        }

        Evidence evidence() {
            return !ended() ? null : failed > 0 ? Evidence.FAILED : findings().stream().allMatch(f -> f == Finding.SAME_BUILD) ? Evidence.PASSED : Evidence.INCONCLUSIVE;
        }
    }

    private final JdbcClient jdbc;

    FixChecks(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    static State state(String bugStatus, List<Check> checks) {
        var decided = checks.stream().filter(c -> c.decision() != null).findFirst();
        if (bugStatus.equals("OPEN") || bugStatus.equals("IN_PROGRESS")) {
            return decided.filter(c -> c.decision().outcome() == Outcome.FAILED).isPresent() ? State.FAILED : State.NOT_RESOLVED;
        }
        var current = checks.stream().filter(Check::current).toList();
        if (bugStatus.equals("RESOLVED") && !current.isEmpty() && current.getFirst().decision() == null) {
            return current.getFirst().evidence() == null ? State.CHECKING : State.DECISION_NEEDED;
        }
        return current.stream().filter(c -> c.decision() != null).findFirst().map(c -> State.valueOf(c.decision().outcome().name())).orElse(State.NOT_CHECKED);
    }

    Fix of(Bugs.Row bug) {
        var checks = jdbc.sql("""
                SELECT r.id, r.display_key, r.status, e.name AS environment, u.display_name AS starter, r.queued_at, g.bug_resolved_at = b.resolved_at AS current,
                    r.target_build_label IS NOT NULL AND r.target_build_label = b.environment_snapshot->>'buildLabel' AS same_build,
                    b.test_case_id IS NULL OR bool_or(c.test_case_id = b.test_case_id) AS linked, count(*) AS total, count(*) FILTER (WHERE c.status = 'PASSED') AS passed,
                    count(*) FILTER (WHERE c.status IN ('FAILED', 'TIMED_OUT')) AS failed, count(*) FILTER (WHERE c.passed_on_retry) AS retried, f.outcome, f.note, d.display_name AS decider, f.created_at AS decided_at
                FROM regression_runs g JOIN bug_reports b ON b.id = g.bug_id JOIN test_runs r ON r.id = g.test_run_id JOIN environments e ON e.id = r.environment_id JOIN users u ON u.id = r.requested_by
                JOIN test_run_cases c ON c.test_run_id = r.id LEFT JOIN fix_verifications f ON f.test_run_id = r.id LEFT JOIN users d ON d.id = f.decided_by
                WHERE g.bug_id = ? GROUP BY r.id, e.name, u.display_name, g.bug_resolved_at, b.id, f.id, d.display_name ORDER BY r.queued_at DESC, r.id""").param(bug.id()).query((r, n) -> {
            var facts = new Facts(r.getString("status"), r.getInt("total"), r.getInt("passed"), r.getInt("failed"), r.getInt("retried"), r.getBoolean("linked"), r.getBoolean("same_build"));
            var decision = r.getString("outcome") == null ? null
                    : new Decision(Outcome.valueOf(r.getString("outcome")), r.getString("note"), r.getString("decider"), r.getObject("decided_at", OffsetDateTime.class).toInstant());
            return new Check(new RunRef(r.getObject("id", UUID.class), r.getString("display_key"), facts.status()), r.getString("environment"), r.getString("starter"),
                    r.getObject("queued_at", OffsetDateTime.class).toInstant(), r.getBoolean("current"), facts.passed(), facts.total(), facts.evidence(), facts.findings(), decision);
        }).list();
        return new Fix(state(bug.status(), checks), checks);
    }

    Instant resolvedAt(UUID bug) {
        return Optional.ofNullable(jdbc.sql("SELECT resolved_at FROM bug_reports WHERE id = ?").param(bug).query(OffsetDateTime.class).single()).map(OffsetDateTime::toInstant).orElseThrow();
    }

    void decide(UUID bug, Check check, Outcome outcome, String note, UUID user) {
        jdbc.sql("INSERT INTO fix_verifications (id, bug_id, test_run_id, bug_resolved_at, evidence, outcome, note, decided_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(UUID.randomUUID(), bug, check.run().id(), resolvedAt(bug).atOffset(ZoneOffset.UTC), check.evidence().name(), outcome.name(), note, user).update();
    }
}
