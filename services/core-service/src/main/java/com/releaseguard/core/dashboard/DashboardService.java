package com.releaseguard.core.dashboard;

import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.common.Checks;
import com.releaseguard.core.dashboard.Figures.CategoryCount;
import com.releaseguard.core.dashboard.Figures.Day;
import com.releaseguard.core.dashboard.Figures.Scope;
import com.releaseguard.core.environment.EnvironmentName;
import com.releaseguard.core.project.Projects;
import com.releaseguard.core.run.RunService;
import com.releaseguard.core.workspace.WorkspaceService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class DashboardService {

    record Query(UUID projectId, String environment, String from, String to) {
    }

    record Filter(UUID projectId, String environment, LocalDate from, LocalDate to, String timezone) {
    }

    record Rated(Map<String, Integer> counts, BigDecimal passRate) {
    }

    record Failures(int total, List<CategoryCount> categories, int notClassified) {
    }

    record Flaky(int total, List<Figures.FlakyTest> tests) {
    }

    record Summary(Filter filter, Instant generatedAt, Map<String, Integer> projects, Map<String, Integer> environments, Map<String, Integer> requirements, Map<String, Integer> testCases, Rated runs,
                   Rated results, Failures failures, List<CategoryCount> confirmedCauses, Flaky flaky, int investigationsToReview, Map<String, Integer> bugs, List<Day> trend, List<?> recentRuns,
                   List<Figures.Health> health) {
    }

    static final int TREND_DAYS = 30;

    private final Figures figures;
    private final Projects projects;
    private final WorkspaceService workspaces;
    private final RunService runs;

    DashboardService(Figures figures, Projects projects, WorkspaceService workspaces, RunService runs) {
        this.figures = figures;
        this.projects = projects;
        this.workspaces = workspaces;
        this.runs = runs;
    }

    static BigDecimal rate(int passed, int failed) {
        return passed + failed == 0 ? null : BigDecimal.valueOf(100L * passed).divide(BigDecimal.valueOf(passed + failed), 1, RoundingMode.HALF_UP);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Summary summary(CurrentUser user, Query query) {
        Checks checks = new Checks();
        EnvironmentName environment = query.environment() == null || query.environment().isBlank() ? null : checks.choice("environment", query.environment(), EnvironmentName.class);
        LocalDate from = checks.day("from", query.from());
        LocalDate to = checks.day("to", query.to());
        if (from != null && to != null && to.isBefore(from)) {
            checks.reject("to", "INVALID_VALUE", "The last day is before the first.");
        }
        checks.done();
        if (query.projectId() != null) {
            projects.get(user, query.projectId());
        }
        String timezone = workspaces.view(user).timezone();
        ZoneId zone = ZoneId.of(timezone);
        String place = environment == null ? null : environment.name();
        Instant start = from == null ? null : from.atStartOfDay(zone).toInstant();
        Instant end = to == null ? null : to.plusDays(1).atStartOfDay(zone).toInstant();
        Scope scope = new Scope(user.workspaceId(), query.projectId(), place, start, end);

        var runCounts = figures.runs(scope);
        var results = figures.results(scope);
        var categories = figures.categories(scope);
        int unsuccessful = results.get("failed") + results.get("timedOut") + results.get("error");
        var flaky = figures.flaky(scope);
        LocalDate last = to == null ? LocalDate.now(zone) : to;
        LocalDate first = from != null && from.isAfter(last.minusDays(TREND_DAYS - 1)) ? from : last.minusDays(TREND_DAYS - 1);
        return new Summary(new Filter(query.projectId(), place, from, to, timezone), Instant.now(), figures.projects(scope), figures.environments(scope), figures.requirements(scope), figures.testCases(scope),
                new Rated(runCounts, rate(runCounts.get("passed"), runCounts.get("failed"))), new Rated(results, rate(results.get("passed"), results.get("failed") + results.get("timedOut"))),
                new Failures(unsuccessful, categories, unsuccessful - categories.stream().mapToInt(CategoryCount::count).sum()), figures.confirmed(scope),
                new Flaky(flaky.size(), flaky.stream().limit(5).toList()), figures.toReview(scope), figures.bugs(scope), days(figures.trend(scope, zone, first, last), first, last),
                runs.recent(user, query.projectId(), place, start, end, 5), figures.health(scope));
    }

    static List<Day> days(List<Day> found, LocalDate first, LocalDate last) {
        Map<LocalDate, Day> byDay = new HashMap<>();
        found.forEach(d -> byDay.put(d.day(), d));
        List<Day> all = new ArrayList<>();
        for (LocalDate day = first; !day.isAfter(last); day = day.plusDays(1)) {
            all.add(byDay.getOrDefault(day, new Day(day, 0, 0, 0)));
        }
        return all;
    }
}
