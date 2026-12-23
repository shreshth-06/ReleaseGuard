package com.releaseguard.core.ai;

import com.releaseguard.core.ai.InvestigationPromptInput.Evidence;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

final class FakeInvestigation {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private record Guess(String category, String why, Evidence because) {
    }

    private FakeInvestigation() {
    }

    static String answer(InvestigationPromptInput input, String scenario) {
        return switch (scenario) {
            case "empty" -> "";
            case "malformed" -> "{\"outcome\": \"HYPOTHESES\", \"summary\": \"Cut off in the mid";
            case "invalid-schema" -> "{\"rootCause\": \"The server\", \"approved\": true}";
            case "repaired" -> input.problems().isEmpty() ? "This is not JSON." : write(good(input.evidence()));
            case "unknown-evidence" -> {
                var answer = good(input.evidence());
                answer.put("summaryEvidenceIds", List.of("E999"));
                yield write(answer);
            }
            default -> write(good(input.evidence()));
        };
    }

    private static String write(Map<String, Object> answer) {
        return JSON.writeValueAsString(answer);
    }

    private static Evidence first(List<Evidence> all, String kind, String... words) {
        return all.stream().filter(e -> e.kind().equals(kind) && (words.length == 0 || List.of(words).stream().anyMatch(e.text()::contains))).findFirst().orElse(null);
    }

    private static Guess guess(List<Evidence> all, Evidence step) {
        Evidence lost = first(all, "NETWORK", " failed", " blocked");
        Evidence broken = first(all, "NETWORK", " answered 5");
        if (first(all, "SIGNALS", "failed on the network: yes") != null || step.text().contains("CONNECTION_FAILED")) {
            return new Guess("NETWORK_FAILURE", "A request may not have reached the application.", lost == null ? step : lost);
        }
        if (broken != null || step.text().contains("HTTP_5")) {
            return new Guess("ENVIRONMENT_FAILURE", "The server may have had an internal problem.", broken == null ? step : broken);
        }
        if (step.text().contains("LOCATOR_") || step.text().contains("REFERENCE_MISSING") || step.text().contains("PAGE_NOT_ALLOWED")) {
            return new Guess("TEST_SCRIPT_ERROR", "The test may point at an element or page that has changed.", step);
        }
        if (step.text().contains("ASSERTION_MISMATCH") || step.text().contains("NOT_VISIBLE")) {
            return new Guess("APPLICATION_BUG", "The application may not do what the requirement asks for.", step);
        }
        return null;
    }

    private static Map<String, Object> good(List<Evidence> all) {
        Evidence result = first(all, "RESULT");
        Evidence step = all.stream().filter(e -> e.kind().equals("STEP") && !e.text().contains(": PASSED")).findFirst().orElse(null);
        Evidence suggestion = first(all, "CLASSIFICATION");
        Guess guess = step == null ? null : guess(all, step);
        boolean differs = guess != null && suggestion != null && suggestion.text().contains("suggests ") && !suggestion.text().contains("suggests " + guess.category());

        List<Object> facts = new ArrayList<>(List.of(Map.of("text", "Simulated: the test did not pass.", "evidenceIds", List.of(result.id()))));
        if (step != null) {
            facts.add(Map.of("text", "Simulated: this is the step that did not pass.", "evidenceIds", List.of(step.id())));
        }
        List<Object> hypotheses = new ArrayList<>();
        if (guess != null) {
            hypotheses.add(Map.of("text", "Simulated: " + guess.why(), "confidenceLabel", differs ? "LOW" : "MEDIUM",
                    "supportingEvidenceIds", guess.because() == step ? List.of(step.id()) : List.of(step.id(), guess.because().id()),
                    "contradictingEvidenceIds", differs ? List.of(suggestion.id()) : List.of(), "unknowns", List.of("Simulated: the source code was not looked at.")));
        }
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("outcome", guess == null ? "INSUFFICIENT_EVIDENCE" : "HYPOTHESES");
        answer.put("summary", "Simulated result, not written by an AI. " + (guess == null ? "The evidence fits no fixed rule, so no cause is suggested." : guess.why()));
        answer.put("summaryEvidenceIds", step == null ? List.of(result.id()) : List.of(result.id(), step.id()));
        answer.put("observedFacts", facts);
        answer.put("probableCategory", guess == null ? "UNKNOWN" : guess.category());
        answer.put("hypotheses", hypotheses);
        answer.put("recommendedChecks", List.of("Simulated: repeat the failing step by hand and compare."));
        answer.put("limitations", List.of("Simulated: a fixed rule chose this answer. It shows the review, not what an AI can do."));
        answer.put("draftBug", guess == null || !guess.category().equals("APPLICATION_BUG") ? null : Map.of("title", "Simulated draft: the application does not behave as expected",
                "observedBehaviour", "Simulated: a step of the approved test did not pass. See the evidence.", "expectedBehaviour", "Simulated: the step passes, as the requirement describes.",
                "evidenceIds", List.of(step.id())));
        return answer;
    }
}
