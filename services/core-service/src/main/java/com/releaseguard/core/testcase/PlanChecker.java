package com.releaseguard.core.testcase;

import com.releaseguard.core.common.Checks;
import com.releaseguard.core.discovery.DiscoveredElement;
import com.releaseguard.core.discovery.ElementCatalog;
import com.releaseguard.core.environment.EnvironmentService.Target;
import com.releaseguard.core.messaging.EventContracts;
import com.releaseguard.core.requirement.Priority;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

@Component
public class PlanChecker {

    enum TestType { FUNCTIONAL, NEGATIVE, EDGE, VALIDATION, REGRESSION, EXPLORATORY }

    public record Problem(String at, String code, String message, boolean open) {
    }

    public record Plan(Map<String, Object> json, List<String> questions, List<Problem> problems, String hash, String fingerprint) {

        public boolean complete() {
            return problems.isEmpty() && questions.isEmpty();
        }
    }

    static final String NOT_VERIFIED = "LOCATOR_NOT_VERIFIED";
    private static final Set<String> ON_ELEMENT = Set.of("CLICK", "FILL", "SELECT_OPTION", "CHECK", "UNCHECK", "WAIT_FOR_VISIBLE",
            "ASSERT_VISIBLE", "ASSERT_TEXT", "ASSERT_VALUE", "ASSERT_COUNT");
    private static final Set<String> ASSERTIONS = Set.of("ASSERT_VISIBLE", "ASSERT_TEXT", "ASSERT_URL_PATH", "ASSERT_VALUE", "ASSERT_COUNT");
    private static final Map<String, Set<String>> ROLES = Map.of(
            "FILL", Set.of("textbox", "searchbox", "spinbutton", "combobox"),
            "ASSERT_VALUE", Set.of("textbox", "searchbox", "spinbutton", "combobox", "slider"),
            "SELECT_OPTION", Set.of("combobox", "listbox"),
            "CHECK", Set.of("checkbox", "radio", "switch"), "UNCHECK", Set.of("checkbox", "switch"));
    private static final Pattern PATH = Pattern.compile("/[A-Za-z0-9/_.~-]{0,299}(\\?[A-Za-z0-9_.~=&+-]{0,200})?");
    private static final JsonMapper JSON = JsonMapper.builder().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();

    private final ElementCatalog elements;
    private final EventContracts contracts;

    PlanChecker(ElementCatalog elements, EventContracts contracts) {
        this.elements = elements;
        this.contracts = contracts;
    }

    public Plan check(Content content, Target target, Set<String> criteria) {
        return new Run(target, criteria).check(content);
    }

    @SuppressWarnings("unchecked")
    static Content contentOf(Map<String, Object> plan, List<String> questions) {
        return new Content((String) plan.get("title"), (String) plan.get("objective"), (String) plan.get("testType"), (String) plan.get("priority"),
                (List<String>) plan.get("criterionIds"), (List<String>) plan.get("preconditions"),
                ((List<Map<String, Object>>) plan.get("steps")).stream().map(PlanChecker::stepOf).toList(),
                ((List<Map<String, Object>>) plan.get("expectedAssertions")).stream().map(PlanChecker::stepOf).toList(), questions);
    }

    private static Step stepOf(Map<String, Object> s) {
        Map<?, ?> source = s.get("source") instanceof Map<?, ?> m ? m : Map.of();
        String snapshot = (String) source.get("snapshotId");
        return new Step((String) s.get("action"), snapshot == null ? null : UUID.fromString(snapshot), (String) source.get("elementKey"),
                (String) s.get("unresolved"), (String) s.get("relativePath"), (String) s.get("valueRef"), (String) s.get("literal"),
                s.get("option") instanceof Map<?, ?> o ? (String) o.get("value") : null, (String) s.get("expectedText"), (String) s.get("matchMode"),
                (String) s.get("expectedPath"), (String) s.get("expectedValue"), (String) s.get("expectedValueRef"), (Integer) s.get("expectedCount"),
                (String) s.get("label"), (String) s.get("criterionId"), (Integer) s.get("timeoutSeconds"));
    }

    static String hash(Object content) {
        try {
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(JSON.writeValueAsString(content).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private final class Run {
        private final Target target;
        private final Set<String> criteria;
        private final List<Problem> problems = new ArrayList<>();
        private final Set<String> refs = new java.util.TreeSet<>();
        private Set<String> chosen = Set.of();

        Run(Target target, Set<String> criteria) {
            this.target = target;
            this.criteria = criteria;
        }

        private void wrong(String at, String code, String message) {
            problems.add(new Problem(at, code, message, false));
        }

        private void open(String at, String code, String message) {
            problems.add(new Problem(at, code, message, true));
        }

        Plan check(Content c) {
            Map<String, Object> plan = new LinkedHashMap<>();
            Checks checks = new Checks();
            plan.put("schemaVersion", 1);
            plan.put("title", checks.line("title", c.title(), 5, 160));
            plan.put("objective", checks.text("objective", c.objective(), 10, 2000));
            TestType type = checks.choice("testType", c.testType(), TestType.class);
            plan.put("testType", type == null ? null : type.name());
            Priority priority = checks.choice("priority", c.priority(), Priority.class);
            plan.put("priority", priority == null ? null : priority.name());
            criteria(c, type);
            plan.put("criterionIds", List.copyOf(chosen));
            plan.put("preconditions", texts(checks, "preconditions", c.preconditions(), 20));
            List<String> questions = texts(checks, "questions", c.questions(), 40);
            problems.addAll(checks.found().stream().map(e -> new Problem(e.field(), e.code(), e.message(), false)).toList());

            List<Map<String, Object>> steps = steps("steps", "S", c.steps());
            List<Map<String, Object>> assertions = steps("expectedAssertions", "A", c.expectedAssertions());
            plan.put("dataRequirements", refs.stream().map(r -> Map.of("name", r, "secret", r.matches(".*(PASS|SECRET|TOKEN|PIN).*"))).toList());
            plan.put("steps", steps);
            plan.put("expectedAssertions", assertions);
            if (!steps.isEmpty() && !"NAVIGATE".equals(steps.getFirst().get("action"))) {
                open("steps[0]", "START_WITH_PAGE", "Start by opening a page.");
            }
            if (problems.isEmpty() && !contracts.violations("json-schema/executable-plan.v1", JSON.writeValueAsString(plan)).isEmpty()) {
                wrong("steps", "PLAN_INVALID", "This test does not follow the test plan format.");
            }
            return new Plan(plan, questions, List.copyOf(problems), hash(plan), hash(List.of(essence(steps), essence(assertions))));
        }

        private void criteria(Content c, TestType type) {
            chosen = new java.util.LinkedHashSet<>(c.criterionIds() == null ? List.of() : c.criterionIds().stream().filter(Objects::nonNull).toList());
            if (criteria == null ? !chosen.isEmpty() : !criteria.containsAll(chosen)) {
                wrong("criterionIds", "CRITERION_UNKNOWN", "Name only acceptance criteria of this requirement revision.");
            } else if (criteria != null && chosen.isEmpty() && type != TestType.EXPLORATORY) {
                wrong("criterionIds", "CRITERION_MISSING", "Name at least one acceptance criterion, or make the test exploratory.");
            }
        }

        private static List<String> texts(Checks checks, String field, List<String> given, int max) {
            List<String> texts = new ArrayList<>();
            if (given != null && given.size() > max) {
                checks.reject(field, "TOO_MANY", "Use at most " + max + ".");
                return texts;
            }
            for (int i = 0; given != null && i < given.size(); i++) {
                texts.add(checks.text(field + "[" + i + "]", given.get(i), 1, 500));
            }
            return texts;
        }

        private List<Map<String, Object>> steps(String list, String letter, List<Step> given) {
            List<Map<String, Object>> steps = new ArrayList<>();
            if (given == null || given.isEmpty() || given.size() > 30) {
                wrong(list, "INVALID_LENGTH", "Use 1 to 30.");
                return steps;
            }
            for (int i = 0; i < given.size(); i++) {
                String at = list + "[" + i + "]";
                Map<String, Object> step = new LinkedHashMap<>();
                step.put("stepKey", letter + (i + 1));
                Step in = given.get(i);
                if (in == null || in.action() == null || !known(in.action(), letter.equals("A"))) {
                    wrong(at, "ACTION_NOT_ALLOWED", "Choose one of the listed actions.");
                } else {
                    step(at, step, in);
                }
                steps.add(step);
            }
            return steps;
        }

        private static boolean known(String action, boolean assertion) {
            return ASSERTIONS.contains(action) || !assertion && (ON_ELEMENT.contains(action) || action.equals("NAVIGATE") || action.equals("SCREENSHOT"));
        }

        private void step(String at, Map<String, Object> step, Step in) {
            step.put("action", in.action());
            int seconds = in.timeoutSeconds() == null ? 15 : in.timeoutSeconds();
            if (seconds < 1 || seconds > 60) {
                wrong(at, "OUT_OF_RANGE", "A step may wait 1 to 60 seconds.");
            }
            step.put("timeoutSeconds", seconds);
            if (in.criterionId() != null && !in.criterionId().isBlank()) {
                if (!chosen.contains(in.criterionId())) {
                    wrong(at, "CRITERION_UNKNOWN", "A step can only prove a criterion that the test names.");
                }
                step.put("criterionId", in.criterionId());
            } else if (at.startsWith("expectedAssertions") && !chosen.isEmpty()) {
                if (chosen.size() == 1) {
                    step.put("criterionId", chosen.iterator().next());
                } else {
                    open(at, "CRITERION_MISSING", "Choose which criterion this result proves.");
                }
            }
            if (ON_ELEMENT.contains(in.action())) {
                element(at + ".locator", step, in);
            }
            switch (in.action()) {
                case "NAVIGATE" -> path(at, step, "relativePath", in.relativePath());
                case "ASSERT_URL_PATH" -> path(at, step, "expectedPath", in.expectedPath());
                case "FILL" -> value(at, step, "valueRef", in.valueRef(), "literal", in.literal());
                case "ASSERT_VALUE" -> value(at, step, "expectedValueRef", in.expectedValueRef(), "expectedValue", in.expectedValue());
                case "SELECT_OPTION" -> {
                    if (text(at, "option", in.option(), 1, 200)) {
                        step.put("option", Map.of("by", "LABEL", "value", in.option()));
                    }
                }
                case "ASSERT_TEXT" -> {
                    if (text(at, "expected text", in.expectedText(), 1, 2000)) {
                        step.put("expectedText", in.expectedText());
                    }
                    step.put("matchMode", "CONTAINS".equals(in.matchMode()) ? "CONTAINS" : "EXACT");
                }
                case "ASSERT_COUNT" -> {
                    if (in.expectedCount() == null || in.expectedCount() < 0 || in.expectedCount() > 1000) {
                        wrong(at, "OUT_OF_RANGE", "Give a count from 0 to 1000.");
                    }
                    step.put("expectedCount", in.expectedCount());
                }
                case "SCREENSHOT" -> {
                    if (text(at, "label", in.label(), 1, 80)) {
                        step.put("label", in.label());
                    }
                }
                default -> {
                }
            }
        }

        private void element(String at, Map<String, Object> step, Step in) {
            String missing;
            if (in.elementRef() == null || in.elementRef().isBlank() || in.snapshotId() == null) {
                boolean explained = in.unresolved() != null && !in.unresolved().isBlank();
                if (explained && !text(at, "reason", in.unresolved(), 1, 500)) {
                    return;
                }
                missing = explained ? in.unresolved().strip() : "No element is chosen yet.";
            } else {
                DiscoveredElement found = elements.element(target.id(), in.snapshotId(), in.elementRef()).orElse(null);
                Set<String> roles = ROLES.get(in.action());
                if (found == null) {
                    missing = "The element " + code(in.elementRef()) + " is not in the discovery.";
                } else if (!found.verified()) {
                    missing = "The element " + code(in.elementRef()) + " was not found exactly once, so it cannot be used.";
                } else if (!target.allowsPage(found.route())) {
                    missing = "The element " + code(in.elementRef()) + " is on a page that is no longer allowed.";
                } else if (roles != null && found.role() != null && !roles.contains(found.role())) {
                    missing = "The element " + code(in.elementRef()) + " is a " + found.role() + ", which does not fit this action.";
                } else {
                    step.put("locator", found.locator());
                    step.put("source", Map.of("snapshotId", in.snapshotId().toString(), "elementKey", found.key()));
                    return;
                }
            }
            step.put("unresolved", missing);
            open(at, NOT_VERIFIED, missing);
        }

        private static String code(String key) {
            return key.matches("EL-[0-9]{3,5}") ? key : "that was named";
        }

        private void path(String at, Map<String, Object> step, String field, String path) {
            String clean = path == null ? "" : path.strip();
            if (!PATH.matcher(clean).matches() || clean.contains("//") || clean.contains("..") || !target.allowsPage(clean.split("\\?")[0])) {
                wrong(at, "ROUTE_NOT_ALLOWED", "Give a path under this environment's allowed routes.");
            } else {
                step.put(field, clean);
            }
        }

        private void value(String at, Map<String, Object> step, String refField, String ref, String textField, String text) {
            if (ref != null && !ref.isBlank()) {
                if (!ref.matches("[A-Z][A-Z0-9_]{1,63}")) {
                    wrong(at, "REFERENCE_UNKNOWN", "Give the name of a test account reference.");
                    return;
                }
                if (!target.refs().containsKey(ref)) {
                    open(at, "REFERENCE_UNKNOWN", "This environment has no test account reference with this name.");
                }
                refs.add(ref);
                step.put(refField, ref);
            } else if (text(at, "text", text, 0, 2000)) {
                step.put(textField, text);
            }
        }

        private boolean text(String at, String name, String value, int min, int max) {
            if (value == null || value.length() < min || value.length() > max || value.codePoints().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\t')) {
                wrong(at, "TEXT_INVALID", "Give the " + name + ", " + (min == 0 ? "at most " : min + " to ") + max + " characters.");
                return false;
            }
            return true;
        }

        private static List<Map<String, Object>> essence(List<Map<String, Object>> steps) {
            Set<String> ignored = new HashSet<>(Set.of("stepKey", "timeoutSeconds", "criterionId", "source"));
            return steps.stream().<Map<String, Object>>map(s -> {
                Map<String, Object> kept = new TreeMap<>(s);
                kept.keySet().removeAll(ignored);
                return kept;
            }).toList();
        }
    }
}
