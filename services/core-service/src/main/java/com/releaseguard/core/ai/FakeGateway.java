package com.releaseguard.core.ai;

import com.releaseguard.core.ai.GenerationPromptInput.Element;
import com.releaseguard.core.ai.LlmFailure.Reason;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

final class FakeGateway implements LlmGateway {

    private static final Pattern SIMULATE = Pattern.compile("simulate:\\s*([a-z-]+)", Pattern.CASE_INSENSITIVE);
    private static final Set<String> BOXES = Set.of("textbox", "searchbox");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Override
    public Answer generateTests(GenerationPromptInput input) throws LlmFailure {
        var named = SIMULATE.matcher(input.guidance());
        String scenario = named.find() ? named.group(1).toLowerCase(java.util.Locale.ROOT) : "success";
        fail(scenario);
        String text = switch (scenario) {
            case "empty" -> "";
            case "malformed" -> "{\"proposedTests\": [{\"title\": \"Cut off in the mid";
            case "invalid-schema" -> "{\"proposedTests\": [{\"title\": \"A test without steps\", \"script\": \"alert(1)\"}]}";
            case "repaired" -> input.problems().isEmpty() ? "This is not JSON." : write(tests(input));
            case "unknown-element" -> write(unknownElement(tests(input)));
            case "ambiguous" -> write(ambiguous(tests(input)));
            default -> write(tests(input));
        };
        return new Answer(text, null, null, null);
    }

    private static void fail(String scenario) throws LlmFailure {
        switch (scenario) {
            case "rate-limit" -> throw new LlmFailure(Reason.RATE_LIMITED, Duration.ofSeconds(1), (String) null);
            case "server-error" -> throw new LlmFailure(Reason.PROVIDER_ERROR, null, (String) null);
            case "timeout" -> throw new LlmFailure(Reason.TIMEOUT, null, (String) null);
            case "refused" -> throw new LlmFailure(Reason.REFUSED, null, (String) null);
            default -> {
            }
        }
    }

    @Override
    public Answer investigate(InvestigationPromptInput input) throws LlmFailure {
        var named = SIMULATE.matcher(input.evidence().stream().filter(e -> e.kind().equals("TEST")).map(InvestigationPromptInput.Evidence::text).findFirst().orElse(""));
        String scenario = named.find() ? named.group(1).toLowerCase(java.util.Locale.ROOT) : "success";
        fail(scenario);
        return new Answer(FakeInvestigation.answer(input, scenario), null, null, null);
    }

    private static String write(List<Map<String, Object>> tests) {
        return JSON.writeValueAsString(Map.of("proposedTests", tests));
    }

    private static List<Map<String, Object>> tests(GenerationPromptInput input) {
        List<Map<String, Object>> tests = new ArrayList<>();
        var open = input.pages().stream().map(page -> input.elements().stream().filter(e -> e.page().equals(page)
                && e.state().equals("anonymous")).toList()).filter(list -> !list.isEmpty()).toList();
        for (int i = 0; i < input.minimumTests(); i++) {
            String type = input.focus().get(i % input.focus().size());
            var criterion = input.criteria().get(i % input.criteria().size());
            List<Map<String, Object>> steps = new ArrayList<>();
            List<Map<String, Object>> assertions = new ArrayList<>();
            String page = input.pages().isEmpty() ? "/" : input.pages().getFirst();
            if (open.isEmpty()) {
                steps.add(step("NAVIGATE", "relativePath", page));
                assertions.add(step("ASSERT_VISIBLE", "unresolved", "No element was discovered that could prove this."));
            } else {
                List<Element> elements = open.get(i % open.size());
                page = elements.getFirst().page();
                steps.add(step("NAVIGATE", "relativePath", page));
                int round = i / open.size();
                elements.stream().filter(e -> BOXES.contains(String.valueOf(e.role()))).skip(round).findFirst().ifPresent(box -> {
                    String ref = input.dataReferences().stream().filter(r -> fits(box, r)).findFirst().orElse(null);
                    steps.add(step("FILL", "elementRef", box.key(), ref == null ? "literal" : "valueRef", ref == null ? "Sample text" : ref));
                });
                assertions.add(step("ASSERT_VISIBLE", "elementRef", elements.get(round * 3 % elements.size()).key(), "criterionId", criterion.id()));
            }
            Map<String, Object> test = new LinkedHashMap<>();
            test.put("title", "Simulated " + type.toLowerCase(java.util.Locale.ROOT) + " test " + (i + 1) + " for " + criterion.id() + " on " + cut(page, 80));
            test.put("objective", "Simulated result, not written by an AI. A fixed rule chose these steps to show how a proposal for "
                    + criterion.id() + " is reviewed.");
            test.put("testType", type);
            test.put("priority", "MEDIUM");
            test.put("criterionIds", List.of(criterion.id()));
            test.put("preconditions", List.of("The browser starts signed out."));
            test.put("steps", steps);
            test.put("expectedAssertions", assertions);
            test.put("ambiguities", new ArrayList<>());
            test.put("clarificationQuestions", new ArrayList<>());
            tests.add(test);
        }
        return tests;
    }

    private static boolean fits(Element box, String reference) {
        String name = String.valueOf(box.name()).toLowerCase(java.util.Locale.ROOT);
        return name.contains("email") && reference.contains("EMAIL") || name.contains("password") && reference.contains("PASSWORD");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> ambiguous(List<Map<String, Object>> tests) {
        var first = tests.getFirst();
        ((List<Object>) first.get("clarificationQuestions")).add("Simulated question: what exactly should the person see?");
        ((List<Object>) first.get("ambiguities")).add("Simulated remark: the requirement does not name the message.");
        ((List<Object>) first.get("steps")).add(step("CLICK", "unresolved", "Simulated: no listed element fits this step."));
        return tests;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> unknownElement(List<Map<String, Object>> tests) {
        ((List<Object>) tests.getFirst().get("steps")).add(step("CLICK", "elementRef", "EL-99999"));
        return tests;
    }

    private static Map<String, Object> step(String action, String... values) {
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("action", action);
        for (String field : List.of("elementRef", "unresolved", "relativePath", "valueRef", "literal", "option", "expectedText", "matchMode",
                "expectedPath", "expectedValue", "expectedValueRef", "expectedCount", "label", "criterionId")) {
            step.put(field, null);
        }
        for (int i = 0; i < values.length; i += 2) {
            step.put(values[i], values[i + 1]);
        }
        step.put("timeoutSeconds", 15);
        return step;
    }

    private static String cut(String text, int length) {
        return text.length() <= length ? text : text.substring(0, length);
    }

    @Override
    public String provider() {
        return "fake";
    }

    @Override
    public String model() {
        return "simulated";
    }

    @Override
    public boolean simulated() {
        return true;
    }
}
