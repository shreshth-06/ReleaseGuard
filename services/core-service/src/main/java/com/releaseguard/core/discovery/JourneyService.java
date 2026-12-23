package com.releaseguard.core.discovery;

import com.releaseguard.core.audit.AuditService;
import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.auth.Role;
import com.releaseguard.core.common.ApiException;
import com.releaseguard.core.common.Checks;
import com.releaseguard.core.environment.EnvironmentService;
import com.releaseguard.core.environment.EnvironmentService.Target;
import com.releaseguard.core.messaging.EventContracts;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
public class JourneyService {

    public record ElementRef(UUID snapshotId, String elementKey) {
    }

    public record StepInput(String action, String relativePath, ElementRef element, String valueRef, String literal, String option) {
    }

    public record Input(String stateKey, List<StepInput> steps, Long version) {
    }

    public record View(UUID id, UUID environmentId, String stateKey, List<Map<String, Object>> steps, String status,
                       String approvedBy, Instant approvedAt, Instant updatedAt, long version) {
    }

    private static final int MAX_JOURNEYS = 10;
    private static final int STEP_SECONDS = 10;
    private static final Pattern STATE = Pattern.compile("[a-z][a-z0-9-]{1,39}");
    private static final Pattern PATH = Pattern.compile("/[A-Za-z0-9/_.~-]{0,499}");
    private static final Pattern PASSWORD = Pattern.compile("(?i).*(passw|passcode|secret|\\bpin\\b).*");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String FIELDS = """
            SELECT j.id, j.environment_id, j.state_key, j.steps, j.status, u.display_name AS approved_by, j.approved_at,
                   j.updated_at, j.version FROM discovery_journeys j LEFT JOIN users u ON u.id = j.approved_by WHERE""";

    private final JdbcClient jdbc;
    private final Discoveries discoveries;
    private final EnvironmentService environments;
    private final AuditService audit;
    private final EventContracts contracts;

    JourneyService(JdbcClient jdbc, Discoveries discoveries, EnvironmentService environments, AuditService audit,
                   EventContracts contracts) {
        this.jdbc = jdbc;
        this.discoveries = discoveries;
        this.environments = environments;
        this.audit = audit;
        this.contracts = contracts;
    }

    private record Row(UUID id, UUID environmentId, String stateKey, String steps, String status, String approvedBy,
                       java.time.OffsetDateTime approvedAt, java.time.OffsetDateTime updatedAt, long version) {
        @SuppressWarnings("unchecked")
        View view() {
            return new View(id, environmentId, stateKey, JSON.readValue(steps, List.class), status, approvedBy,
                    approvedAt == null ? null : approvedAt.toInstant(), updatedAt.toInstant(), version);
        }
    }

    @Transactional(readOnly = true)
    public List<View> list(CurrentUser user, UUID environmentId) {
        environments.target(user, environmentId);
        return jdbc.sql(FIELDS + " j.environment_id = ? ORDER BY j.state_key").param(environmentId).query(Row.class)
                .stream().map(Row::view).toList();
    }

    List<Map<String, Object>> approved(UUID environmentId) {
        return jdbc.sql(FIELDS + " j.environment_id = ? AND j.status = 'APPROVED' ORDER BY j.state_key").param(environmentId)
                .query(Row.class).stream().map(Row::view).map(j -> Map.<String, Object>of("stateKey", j.stateKey(), "steps", j.steps())).toList();
    }

    @Transactional
    public View create(CurrentUser user, UUID environmentId, Input input) {
        user.require(Role.ADMIN, Role.QA_LEAD, Role.QA_ENGINEER);
        Target target = environments.writableTarget(user, environmentId);
        Checks checks = new Checks();
        String state = state(checks, input.stateKey());
        var steps = steps(checks, target, input.steps());
        checks.done();
        jdbc.sql("SELECT id FROM environments WHERE id = ? FOR UPDATE").param(environmentId).query(UUID.class).single();
        if (jdbc.sql("SELECT count(*) FROM discovery_journeys WHERE environment_id = ?").param(environmentId).query(Integer.class).single() >= MAX_JOURNEYS) {
            throw ApiException.conflict("TOO_MANY_JOURNEYS", "An environment can have at most " + MAX_JOURNEYS + " journeys.");
        }
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("""
                    INSERT INTO discovery_journeys (id, environment_id, state_key, steps, status, created_by, updated_at)
                    VALUES (?, ?, ?, ?::jsonb, 'DRAFT', ?, now())""")
                    .params(id, environmentId, state, JSON.writeValueAsString(steps), user.id()).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("DUPLICATE_STATE", "This environment already has a journey with this name.");
        }
        View saved = find(user, id);
        record(user, target, "JOURNEY_CREATED", null, saved);
        return saved;
    }

    @Transactional
    public View update(CurrentUser user, UUID id, Input input) {
        user.require(Role.ADMIN, Role.QA_LEAD, Role.QA_ENGINEER);
        View before = find(user, id);
        Target target = environments.writableTarget(user, before.environmentId());
        Checks checks = new Checks();
        checks.version(input.version());
        if (input.stateKey() != null && !input.stateKey().equals(before.stateKey())) {
            checks.reject("stateKey", "NOT_EDITABLE", "Add another journey instead of renaming this one.");
        }
        var steps = steps(checks, target, input.steps());
        checks.done();
        change("UPDATE discovery_journeys SET steps = ?::jsonb, status = 'DRAFT', approved_by = NULL, approved_at = NULL,"
                + " updated_at = now(), version = version + 1 WHERE id = ? AND version = ?", JSON.writeValueAsString(steps), id, input.version());
        View after = find(user, id);
        record(user, target, "JOURNEY_CHANGED", before, after);
        return after;
    }

    @Transactional
    public View approve(CurrentUser user, UUID id, Long version) {
        user.require(Role.ADMIN, Role.QA_LEAD);
        View before = find(user, id);
        Target target = environments.writableTarget(user, before.environmentId());
        Checks checks = new Checks();
        checks.version(version);
        checks.done();
        change("UPDATE discovery_journeys SET status = 'APPROVED', approved_by = ?, approved_at = now(), updated_at = now(),"
                + " version = version + 1 WHERE id = ? AND version = ?", user.id(), id, version);
        View after = find(user, id);
        record(user, target, "JOURNEY_APPROVED", before, after);
        return after;
    }

    @Transactional
    public void delete(CurrentUser user, UUID id) {
        user.require(Role.ADMIN, Role.QA_LEAD);
        View before = find(user, id);
        Target target = environments.writableTarget(user, before.environmentId());
        jdbc.sql("DELETE FROM discovery_journeys WHERE id = ?").param(id).update();
        record(user, target, "JOURNEY_DELETED", before, null);
    }

    private void change(String sql, Object... values) {
        if (jdbc.sql(sql).params(values).update() == 0) {
            throw ApiException.stale();
        }
    }

    private View find(CurrentUser user, UUID id) {
        View found = jdbc.sql(FIELDS + " j.id = ?").param(id).query(Row.class).optional().map(Row::view).orElseThrow(ApiException::notFound);
        environments.target(user, found.environmentId());
        return found;
    }

    private void record(CurrentUser user, Target target, String action, View before, View after) {
        audit.record(user, target.projectId(), "ENVIRONMENT", target.id(), action, describe(before), describe(after));
    }

    private static Map<String, Object> describe(View journey) {
        if (journey == null) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("journey", journey.stateKey());
        map.put("status", journey.status());
        map.put("steps", journey.steps().stream().map(JourneyService::describe).toList());
        return map;
    }

    private static String describe(Map<String, Object> step) {
        Object at = step.get("locator") instanceof Map<?, ?> l ? l.get("value") : step.get("relativePath");
        return step.get("action") + " " + at + (step.containsKey("valueRef") ? " with " + step.get("valueRef")
                : step.containsKey("literal") ? " with typed text" : "");
    }

    private static String state(Checks checks, String value) {
        String state = checks.line("stateKey", value, 2, 40);
        if (!state.isEmpty() && (!STATE.matcher(state).matches() || state.equals("anonymous"))) {
            checks.reject("stateKey", "INVALID_VALUE", "Use small letters, numbers and -, such as signed-in. \"anonymous\" is taken.");
        }
        return state;
    }

    private List<Map<String, Object>> steps(Checks checks, Target target, List<StepInput> given) {
        List<Map<String, Object>> steps = new ArrayList<>();
        if (given == null || given.isEmpty() || given.size() > 20) {
            checks.reject("steps", "INVALID_LENGTH", "Use 1 to 20 steps.");
            return steps;
        }
        int wrong = 0;
        for (int i = 0; i < given.size(); i++) {
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("stepKey", "S" + (i + 1));
            step.put("timeoutSeconds", STEP_SECONDS);
            String problem = given.get(i) == null ? "Choose an action." : step(step, target, given.get(i), i == 0);
            if (problem != null) {
                checks.reject("steps[" + i + "]", "STEP_INVALID", "Step " + (i + 1) + ": " + problem);
                wrong++;
            }
            steps.add(step);
        }
        if (wrong == 0 && !contracts.violations("json-schema/discovery-journey.v1",
                JSON.writeValueAsString(Map.of("stateKey", "check", "steps", steps))).isEmpty()) {
            checks.reject("steps", "STEP_INVALID", "These steps do not follow the journey format.");
        }
        return steps;
    }

    private String step(Map<String, Object> step, Target target, StepInput in, boolean first) {
        String action = in.action() == null ? "" : in.action();
        if (first && !action.equals("NAVIGATE")) {
            return "Start by opening a page.";
        }
        step.put("action", action);
        if (action.equals("NAVIGATE")) {
            String path = in.relativePath() == null ? "" : in.relativePath().strip();
            if (!PATH.matcher(path).matches() || path.contains("//") || path.contains("..") || !target.allowsPage(path)) {
                return "Give a path under this environment's allowed routes.";
            }
            step.put("relativePath", path);
            return null;
        }
        if (!List.of("CLICK", "FILL", "SELECT_OPTION", "CHECK", "UNCHECK", "WAIT_FOR_VISIBLE").contains(action)) {
            return "Choose one of the listed actions.";
        }
        var found = in.element() == null || in.element().snapshotId() == null ? null
                : discoveries.element(target.id(), in.element().snapshotId(), in.element().elementKey()).orElse(null);
        if (found == null) {
            return "Choose an element from a discovery of this environment.";
        }
        if (!found.verification().equals("VERIFIED")) {
            return "Choose an element that was found exactly once.";
        }
        step.put("locator", found.locator());
        step.put("source", Map.of("snapshotId", in.element().snapshotId().toString(), "elementKey", found.elementKey()));
        if (action.equals("FILL")) {
            if (in.valueRef() != null && !in.valueRef().isBlank()) {
                if (!target.refs().containsKey(in.valueRef())) {
                    return "This environment has no test account reference with this name.";
                }
                step.put("valueRef", in.valueRef());
            } else if (PASSWORD.matcher(String.valueOf(found.accessibleName()) + " " + found.testId()).matches()) {
                return "Use a test account reference for a password, never the password itself.";
            } else if (in.literal() == null || in.literal().length() > 2000) {
                return "Give the text to type, up to 2000 characters.";
            } else {
                step.put("literal", in.literal());
            }
        }
        if (action.equals("SELECT_OPTION")) {
            if (in.option() == null || in.option().isBlank() || in.option().length() > 200) {
                return "Give the option's visible text, up to 200 characters.";
            }
            step.put("option", Map.of("by", "LABEL", "value", in.option().strip()));
        }
        return null;
    }
}
