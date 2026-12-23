package com.releaseguard.core.dashboard;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;
import org.springframework.stereotype.Repository;

@Repository
class Figures {

    record Scope(UUID workspace, UUID project, String environment, Instant from, Instant to) {
    }

    record CategoryCount(String category, int count) {
    }

    record FlakyTest(UUID testCaseId, String displayKey, String title, UUID resultId, int passes, int failures, int comparableRuns, BigDecimal riskScore) {
    }

    record Day(LocalDate day, int passed, int failed, int error) {
    }

    record ProjectRef(UUID id, String projectKey, String name) {
    }

    record Place(UUID id, String name, String status) {
    }

    record LastRun(UUID id, String displayKey, String status) {
    }

    record Health(ProjectRef project, Place environment, int approvedTests, int runs, int passed, int failed, BigDecimal passRate, LastRun lastRun) {
    }

    private static final String PROJECT = " p.workspace_id = :workspace AND (CAST(:project AS uuid) IS NULL OR p.id = CAST(:project AS uuid)) ";
    private static final String ANY_PLACE = " CAST(:environment AS text) IS NULL ";
    private static final String RUNS = """
             FROM test_runs r JOIN environments e ON e.id = r.environment_id WHERE r.workspace_id = :workspace AND (CAST(:project AS uuid) IS NULL OR r.project_id = CAST(:project AS uuid))
            AND (CAST(:environment AS text) IS NULL OR e.name = :environment) AND""" + during("r.queued_at");
    private static final String RESULTS = " FROM test_run_cases c JOIN (SELECT r.*" + RUNS + ") r ON r.id = c.test_run_id ";

    private final JdbcClient jdbc;

    Figures(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static String during(String column) {
        return " (CAST(:from AS timestamptz) IS NULL OR " + column + " >= :from) AND (CAST(:to AS timestamptz) IS NULL OR " + column + " < :to) ";
    }

    private StatementSpec sql(String sql, Scope s) {
        return jdbc.sql(sql).param("workspace", s.workspace()).param("project", s.project()).param("environment", s.environment())
                .param("from", s.from() == null ? null : s.from().atOffset(ZoneOffset.UTC)).param("to", s.to() == null ? null : s.to().atOffset(ZoneOffset.UTC));
    }

    private Map<String, Integer> counts(String sql, Scope scope) {
        return sql(sql, scope).query((ResultSet r, int n) -> {
            Map<String, Integer> counts = new LinkedHashMap<>();
            ResultSetMetaData columns = r.getMetaData();
            for (int i = 1; i <= columns.getColumnCount(); i++) {
                counts.put(columns.getColumnLabel(i), r.getInt(i));
            }
            return counts;
        }).single();
    }

    private static String when(String name, String condition) {
        return ", count(*) FILTER (WHERE " + condition + ") AS \"" + name + "\"";
    }

    Map<String, Integer> projects(Scope s) {
        return counts("SELECT count(*) AS total" + when("active", "p.status = 'ACTIVE'") + when("connectionError", "p.status = 'CONNECTION_ERROR'") + when("archived", "p.status = 'ARCHIVED'")
                + " FROM projects p WHERE" + PROJECT + "AND (" + ANY_PLACE + "OR EXISTS (SELECT 1 FROM environments e WHERE e.project_id = p.id AND e.name = :environment))", s);
    }

    Map<String, Integer> environments(Scope s) {
        return counts("SELECT count(*) AS total" + when("active", "e.status = 'ACTIVE'") + when("connectionError", "e.status = 'CONNECTION_ERROR'") + when("disabled", "e.status = 'DISABLED'")
                + " FROM environments e JOIN projects p ON p.id = e.project_id WHERE" + PROJECT + "AND (" + ANY_PLACE + "OR e.name = :environment)", s);
    }

    Map<String, Integer> requirements(Scope s) {
        String tests = "SELECT 1 FROM test_cases t JOIN test_case_versions v ON v.test_case_id = t.id JOIN environments e ON e.id = v.environment_id WHERE t.requirement_id = q.id AND t.status <> 'ARCHIVED' AND ("
                + ANY_PLACE + "OR e.name = :environment)";
        return counts("SELECT count(*) AS total" + when("withApprovedTest", "EXISTS (" + tests + " AND v.status = 'APPROVED')") + " FROM requirements q JOIN projects p ON p.id = q.project_id WHERE q.archived_at IS NULL AND"
                + PROJECT + "AND" + during("q.created_at") + "AND (" + ANY_PLACE + "OR EXISTS (" + tests + "))", s);
    }

    Map<String, Integer> testCases(Scope s) {
        return counts("SELECT count(*) AS total" + when("approved", "t.status = 'APPROVED'") + when("toReview", "t.status IN ('NEEDS_REVIEW', 'NEEDS_INPUT')") + when("draft", "t.status = 'DRAFT'")
                + when("rejected", "t.status = 'REJECTED'") + """
                 FROM test_cases t JOIN projects p ON p.id = t.project_id JOIN test_case_versions v ON v.test_case_id = t.id AND v.version_number = t.current_version_number
                JOIN environments e ON e.id = v.environment_id WHERE t.status <> 'ARCHIVED' AND""" + PROJECT + "AND" + during("t.created_at") + "AND (" + ANY_PLACE + "OR e.name = :environment)", s);
    }

    Map<String, Integer> runs(Scope s) {
        return counts("SELECT count(*) AS total" + when("queued", "r.status = 'QUEUED'") + when("running", "r.status = 'RUNNING'") + when("passed", "r.status = 'PASSED'") + when("failed", "r.status = 'FAILED'")
                + when("error", "r.status = 'ERROR'") + when("timedOut", "r.status = 'TIMED_OUT'") + when("cancelled", "r.status = 'CANCELLED'") + when("regression", "r.trigger_type = 'REGRESSION'") + RUNS, s);
    }

    Map<String, Integer> results(Scope s) {
        return counts("SELECT count(*) AS total" + when("waiting", "c.status IN ('QUEUED', 'RUNNING')") + when("passed", "c.status = 'PASSED'") + when("failed", "c.status = 'FAILED'")
                + when("timedOut", "c.status = 'TIMED_OUT'") + when("error", "c.status = 'ERROR'") + when("skipped", "c.status = 'SKIPPED'") + when("cancelled", "c.status = 'CANCELLED'")
                + when("passedOnRetry", "c.passed_on_retry") + RESULTS, s);
    }

    List<CategoryCount> categories(Scope s) {
        return sql("SELECT f.category, count(*)::int AS count" + RESULTS + """
                JOIN LATERAL (SELECT * FROM failure_classifications x WHERE x.test_run_case_id = c.id ORDER BY x.attempt_number DESC LIMIT 1) f ON f.status = 'COMPLETED'
                WHERE c.status IN ('FAILED', 'TIMED_OUT', 'ERROR') GROUP BY f.category ORDER BY count(*) DESC, f.category""", s).query(CategoryCount.class).list();
    }

    List<CategoryCount> confirmed(Scope s) {
        return sql("SELECT i.confirmed_category AS category, count(*)::int AS count" + RESULTS + """
                JOIN LATERAL (SELECT * FROM investigations x WHERE x.test_run_case_id = c.id AND x.cause_confirmed ORDER BY x.reviewed_at DESC LIMIT 1) i ON true
                GROUP BY i.confirmed_category ORDER BY count(*) DESC, i.confirmed_category""", s).query(CategoryCount.class).list();
    }

    List<FlakyTest> flaky(Scope s) {
        return sql("WITH ended AS (SELECT c.id, c.test_case_id, c.test_case_version_id, c.status = 'PASSED' AS ok, r.id AS run_id, r.completed_at, r.environment_id, r.browser, r.target_build_label, "
                + "r.environment_snapshot->>'configurationVersion' AS configuration, row_number() OVER (PARTITION BY c.test_case_id ORDER BY r.completed_at DESC, r.id) AS age" + RESULTS + """
                WHERE c.status IN ('PASSED', 'FAILED', 'TIMED_OUT') AND r.status NOT IN ('QUEUED', 'RUNNING')),
                alike AS (SELECT e.id, e.test_case_id, e.test_case_version_id, e.ok, row_number() OVER newest_first AS place, e.ok <> lag(e.ok) OVER newest_first AS changed
                    FROM ended e JOIN ended n ON n.age = 1 AND n.test_case_id = e.test_case_id AND n.test_case_version_id = e.test_case_version_id AND n.environment_id = e.environment_id
                        AND n.configuration = e.configuration AND n.browser = e.browser AND n.target_build_label = e.target_build_label
                    WINDOW newest_first AS (PARTITION BY e.test_case_id ORDER BY e.completed_at DESC, e.run_id)),
                judged AS (SELECT test_case_id, test_case_version_id, (array_agg(id ORDER BY place) FILTER (WHERE NOT ok))[1] AS result_id, count(*) FILTER (WHERE ok) AS passes,
                        count(*) FILTER (WHERE NOT ok) AS failures, count(*) AS comparable_runs, count(*) FILTER (WHERE changed) AS changes
                    FROM alike WHERE place <= 10 GROUP BY test_case_id, test_case_version_id HAVING count(*) >= 5 AND bool_or(ok) AND NOT bool_and(ok))
                SELECT j.test_case_id, t.display_key, v.title, j.result_id, j.passes, j.failures, j.comparable_runs,
                    round((2.0 * least(j.passes, j.failures) / j.comparable_runs + 1.0 * j.changes / (j.comparable_runs - 1)) / 2, 2) AS risk_score
                FROM judged j JOIN test_cases t ON t.id = j.test_case_id JOIN test_case_versions v ON v.id = j.test_case_version_id
                WHERE t.status <> 'ARCHIVED' ORDER BY risk_score DESC, t.display_key""", s).query(FlakyTest.class).list();
    }

    int toReview(Scope s) {
        return sql("SELECT count(*)::int FROM investigations i JOIN projects p ON p.id = i.project_id JOIN test_run_cases c ON c.id = i.test_run_case_id JOIN test_runs r ON r.id = c.test_run_id "
                + "JOIN environments e ON e.id = r.environment_id WHERE i.status = 'READY_FOR_REVIEW' AND" + PROJECT + "AND" + during("i.created_at") + "AND (" + ANY_PLACE + "OR e.name = :environment)", s)
                .query(Integer.class).single();
    }

    Map<String, Integer> bugs(Scope s) {
        String verified = "EXISTS (SELECT 1 FROM fix_verifications f WHERE f.bug_id = b.id AND f.bug_resolved_at = b.resolved_at AND f.outcome = 'VERIFIED' AND NOT EXISTS "
                + "(SELECT 1 FROM fix_verifications l WHERE l.bug_id = b.id AND l.bug_resolved_at = b.resolved_at AND l.created_at > f.created_at))";
        return counts("SELECT count(*) AS total" + when("open", "b.status = 'OPEN'") + when("inProgress", "b.status = 'IN_PROGRESS'") + when("resolved", "b.status = 'RESOLVED'")
                + when("closed", "b.status = 'CLOSED'") + when("fixNotVerified", "b.status = 'RESOLVED' AND NOT " + verified) + " FROM bug_reports b JOIN projects p ON p.id = b.project_id WHERE" + PROJECT + "AND"
                + during("b.created_at") + "AND (" + ANY_PLACE + "OR EXISTS (SELECT 1 FROM test_runs r JOIN environments e ON e.id = r.environment_id WHERE r.id = b.test_run_id AND e.name = :environment))", s);
    }

    List<Day> trend(Scope s, ZoneId zone, LocalDate first, LocalDate last) {
        return sql("SELECT (r.queued_at AT TIME ZONE :zone)::date AS day, count(*) FILTER (WHERE c.status = 'PASSED') AS passed, count(*) FILTER (WHERE c.status IN ('FAILED', 'TIMED_OUT')) AS failed, "
                + "count(*) FILTER (WHERE c.status = 'ERROR') AS error" + RESULTS + "WHERE r.queued_at >= :first AND r.queued_at < :last GROUP BY 1 ORDER BY 1", s).param("zone", zone.getId())
                .param("first", first.atStartOfDay(zone).toOffsetDateTime()).param("last", last.plusDays(1).atStartOfDay(zone).toOffsetDateTime())
                .query((r, n) -> new Day(r.getObject("day", LocalDate.class), r.getInt("passed"), r.getInt("failed"), r.getInt("error"))).list();
    }

    List<Health> health(Scope s) {
        return sql("""
                SELECT p.id AS project_id, p.project_key, p.name AS project_name, n.id, n.name, n.status,
                    (SELECT count(*) FROM test_cases t JOIN test_case_versions v ON v.test_case_id = t.id AND v.version_number = t.current_version_number WHERE t.project_id = p.id AND t.status = 'APPROVED' AND v.environment_id = n.id) AS approved,
                    (SELECT count(*)""" + RUNS + "AND r.environment_id = n.id) AS runs, x.passed, x.failed, l.id AS run_id, l.display_key AS run_key, l.status AS run_status "
                + "FROM projects p JOIN environments n ON n.project_id = p.id CROSS JOIN LATERAL (SELECT count(*) FILTER (WHERE c.status = 'PASSED') AS passed, count(*) FILTER (WHERE c.status IN ('FAILED', 'TIMED_OUT')) AS failed"
                + RESULTS + "WHERE r.environment_id = n.id) x LEFT JOIN LATERAL (SELECT r.id, r.display_key, r.status, r.queued_at" + RUNS + "AND r.environment_id = n.id ORDER BY r.queued_at DESC LIMIT 1) l ON true WHERE" + PROJECT
                + "AND (" + ANY_PLACE + "OR n.name = :environment) AND (p.status <> 'ARCHIVED' OR CAST(:project AS uuid) IS NOT NULL) ORDER BY l.queued_at DESC NULLS LAST, p.name, n.name LIMIT 50", s)
                .query(Figures::health).list();
    }

    private static Health health(ResultSet r, int n) throws SQLException {
        UUID run = r.getObject("run_id", UUID.class);
        return new Health(new ProjectRef(r.getObject("project_id", UUID.class), r.getString("project_key"), r.getString("project_name")), new Place(r.getObject("id", UUID.class), r.getString("name"), r.getString("status")),
                r.getInt("approved"), r.getInt("runs"), r.getInt("passed"), r.getInt("failed"), DashboardService.rate(r.getInt("passed"), r.getInt("failed")),
                run == null ? null : new LastRun(run, r.getString("run_key"), r.getString("run_status")));
    }
}
