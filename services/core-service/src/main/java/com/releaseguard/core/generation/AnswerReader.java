package com.releaseguard.core.generation;

import com.releaseguard.core.aicall.AiCalls.Read;
import com.releaseguard.core.messaging.EventContracts;
import com.releaseguard.core.testcase.Content;
import com.releaseguard.core.testcase.Step;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
class AnswerReader {

    record Answer(List<Test> proposedTests) {
    }

    record Test(String title, String objective, String testType, String priority, List<String> criterionIds, List<String> preconditions,
                List<AnswerStep> steps, List<AnswerStep> expectedAssertions, List<String> ambiguities, List<String> clarificationQuestions) {
    }

    record AnswerStep(String action, String elementRef, String unresolved, String relativePath, String valueRef, String literal, String option,
                      String expectedText, String matchMode, String expectedPath, String expectedValue, String expectedValueRef,
                      Integer expectedCount, String label, String criterionId, Integer timeoutSeconds) {
    }

    private static final int LONGEST = 600_000;
    private static final Set<String> WITHOUT_ELEMENT = Set.of("NAVIGATE", "ASSERT_URL_PATH", "SCREENSHOT");
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

    private final EventContracts contracts;

    AnswerReader(EventContracts contracts) {
        this.contracts = contracts;
    }

    Read<List<Content>> read(String text, UUID requirement, int revision, UUID snapshot) {
        if (text == null || text.isBlank()) {
            return new Read<>(List.of(), List.of("The answer was empty."));
        }
        if (text.length() > LONGEST) {
            return new Read<>(List.of(), List.of("The answer was too long."));
        }
        try {
            JsonNode json = JSON.readTree(text);
            var problems = contracts.violations("json-schema/ai-test-answer.v1", json.toString());
            if (!problems.isEmpty()) {
                return new Read<>(List.of(), problems);
            }
            Answer answer = JSON.treeToValue(json, Answer.class);
            problems = contracts.violations("json-schema/ai-test-plan.v1", JSON.writeValueAsString(plan(answer, requirement, revision, snapshot)));
            return problems.isEmpty() ? new Read<>(answer.proposedTests().stream().map(t -> content(t, snapshot)).toList(), problems)
                    : new Read<>(List.of(), problems);
        } catch (JacksonException e) {
            return new Read<>(List.of(), List.of("The answer was not valid JSON."));
        }
    }

    private static Map<String, Object> plan(Answer answer, UUID requirement, int revision, UUID snapshot) {
        List<Map<String, Object>> tests = new ArrayList<>();
        for (Test t : answer.proposedTests()) {
            Map<String, Object> test = new LinkedHashMap<>();
            test.put("temporaryKey", "T" + (tests.size() + 1));
            test.put("title", t.title());
            test.put("objective", t.objective());
            test.put("testType", t.testType());
            test.put("priority", t.priority());
            test.put("criterionIds", t.criterionIds());
            test.put("preconditions", t.preconditions());
            test.put("dataRequirements", Stream.concat(t.steps().stream(), t.expectedAssertions().stream())
                    .flatMap(s -> Stream.of(nothing(s.valueRef()), nothing(s.expectedValueRef()))).filter(Objects::nonNull).distinct()
                    .map(name -> Map.of("name", name, "secret", true)).toList());
            test.put("steps", steps("S", t.steps()));
            test.put("expectedAssertions", steps("A", t.expectedAssertions()));
            test.put("ambiguities", t.ambiguities());
            test.put("clarificationQuestions", t.clarificationQuestions());
            tests.add(test);
        }
        return Map.of("schemaVersion", 1, "requirementId", requirement.toString(), "requirementVersion", revision, "snapshotId", snapshot.toString(),
                "proposedTests", tests);
    }

    private static String nothing(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    private static List<Map<String, Object>> steps(String letter, List<AnswerStep> given) {
        List<Map<String, Object>> steps = new ArrayList<>();
        for (AnswerStep s : given) {
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("stepKey", letter + (steps.size() + 1));
            step.put("action", s.action());
            step.put("timeoutSeconds", s.timeoutSeconds());
            if (!WITHOUT_ELEMENT.contains(s.action())) {
                step.put("elementRef", s.elementRef());
            } else {
                put(step, "elementRef", s.elementRef());
            }
            put(step, "unresolved", nothing(s.unresolved()));
            put(step, "relativePath", nothing(s.relativePath()));
            put(step, "valueRef", nothing(s.valueRef()));
            put(step, "literal", s.action().equals("FILL") && nothing(s.valueRef()) == null ? s.literal() : nothing(s.literal()));
            put(step, "option", nothing(s.option()) == null ? null : Map.of("by", "LABEL", "value", s.option()));
            put(step, "expectedText", s.action().equals("ASSERT_TEXT") ? s.expectedText() : nothing(s.expectedText()));
            put(step, "matchMode", s.matchMode());
            put(step, "expectedPath", nothing(s.expectedPath()));
            put(step, "expectedValue", s.action().equals("ASSERT_VALUE") && nothing(s.expectedValueRef()) == null ? s.expectedValue() : nothing(s.expectedValue()));
            put(step, "expectedValueRef", nothing(s.expectedValueRef()));
            put(step, "expectedCount", s.expectedCount());
            put(step, "label", nothing(s.label()));
            put(step, "criterionId", nothing(s.criterionId()));
            steps.add(step);
        }
        return steps;
    }

    private static void put(Map<String, Object> step, String field, Object value) {
        if (value != null) {
            step.put(field, value);
        }
    }

    private static Content content(Test t, UUID snapshot) {
        return new Content(t.title(), t.objective(), t.testType(), t.priority(), t.criterionIds(), t.preconditions(), steps(t.steps(), snapshot),
                steps(t.expectedAssertions(), snapshot), Stream.concat(t.clarificationQuestions().stream(), t.ambiguities().stream()).toList());
    }

    private static List<Step> steps(List<AnswerStep> given, UUID snapshot) {
        return given.stream().map(s -> new Step(s.action(), snapshot, s.elementRef(), s.unresolved(), s.relativePath(), s.valueRef(), s.literal(),
                s.option(), s.expectedText(), s.matchMode(), s.expectedPath(), s.expectedValue(), s.expectedValueRef(), s.expectedCount(), s.label(),
                s.criterionId(), s.timeoutSeconds())).toList();
    }
}
