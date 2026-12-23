package com.releaseguard.core.investigation;

import com.releaseguard.core.aicall.AiCalls.Read;
import com.releaseguard.core.messaging.EventContracts;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
class AnalysisReader {

    private static final int LONGEST = 100_000;
    private static final Pattern QUOTE = Pattern.compile("[“\"]([^”\"]{3,})[”\"]");
    private static final Pattern CERTAIN = Pattern.compile("\\broot[- ]?cause|\\bconfirmed (?:cause|bug|defect|fault)\\b|\\b(?:cause|bug|defect|fault) (?:is|was|has been) (?:confirmed|proven)\\b"
            + "|\\bproves? that\\b|\\bproven\\b|\\b(?:definitely|certainly|undoubtedly)\\b", Pattern.CASE_INSENSITIVE);
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

    private final EventContracts contracts;

    AnalysisReader(EventContracts contracts) {
        this.contracts = contracts;
    }

    Read<JsonNode> read(String text, List<Item> evidence) {
        if (text == null || text.isBlank()) {
            return refused("The answer was empty.");
        }
        if (text.length() > LONGEST) {
            return refused("The answer was too long.");
        }
        ObjectNode answer;
        try {
            JsonNode json = JSON.readTree(text);
            var problems = contracts.violations("json-schema/ai-investigation-answer.v1", json.toString());
            if (!problems.isEmpty()) {
                return new Read<>(null, problems);
            }
            answer = (ObjectNode) json;
        } catch (JacksonException e) {
            return refused("The answer was not valid JSON.");
        }
        var problems = new Claims(evidence).check(answer);
        if (!problems.isEmpty()) {
            return new Read<>(null, problems);
        }
        answer.put("schemaVersion", 1);
        answer.putArray("regressionSuggestions");
        problems = contracts.violations("json-schema/investigation.v1", answer.toString());
        return new Read<>(problems.isEmpty() ? answer : null, problems);
    }

    private static Read<JsonNode> refused(String problem) {
        return new Read<>(null, List.of(problem));
    }

    private static final class Claims {
        private final Map<String, Item> known;
        private final List<String> problems = new ArrayList<>();

        Claims(List<Item> evidence) {
            known = evidence.stream().collect(Collectors.toMap(Item::id, Function.identity()));
        }

        List<String> check(JsonNode a) {
            claim("summary", a.path("summary").asString(), a.path("summaryEvidenceIds"), "summaryEvidenceIds", true);
            each(a.path("observedFacts"), (at, fact) -> {
                var named = claim(at + ".text", fact.path("text").asString(), fact.path("evidenceIds"), at + ".evidenceIds", true);
                notOnlyTheModel(at, named);
            });
            each(a.path("hypotheses"), (at, h) -> {
                var supporting = claim(at + ".text", h.path("text").asString(), h.path("supportingEvidenceIds"), at + ".supportingEvidenceIds", false);
                var against = items(h.path("contradictingEvidenceIds"), at + ".contradictingEvidenceIds");
                notOnlyTheModel(at, supporting);
                if (against.stream().anyMatch(supporting::contains)) {
                    problems.add(at + ": the same evidence cannot support and contradict it");
                }
            });
            JsonNode draft = a.path("draftBug");
            if (draft.isObject()) {
                claim("draftBug.observedBehaviour", draft.path("observedBehaviour").asString(), draft.path("evidenceIds"), "draftBug.evidenceIds", true);
                sure("draftBug.title", draft.path("title").asString());
                sure("draftBug.expectedBehaviour", draft.path("expectedBehaviour").asString());
            }
            boolean insufficient = a.path("outcome").asString().equals("INSUFFICIENT_EVIDENCE");
            boolean unknown = a.path("probableCategory").asString().equals("UNKNOWN");
            if (insufficient && (!unknown || !a.path("hypotheses").isEmpty() || draft.isObject())) {
                problems.add("outcome: INSUFFICIENT_EVIDENCE needs probableCategory UNKNOWN, no hypotheses and no draftBug");
            }
            if (!insufficient && a.path("hypotheses").isEmpty()) {
                problems.add("outcome: HYPOTHESES needs at least one hypothesis");
            }
            if (draft.isObject() && !a.path("probableCategory").asString().equals("APPLICATION_BUG")) {
                problems.add("draftBug: only for APPLICATION_BUG");
            }
            return problems;
        }

        private static void each(JsonNode list, java.util.function.BiConsumer<String, JsonNode> check) {
            for (int i = 0; i < list.size(); i++) {
                String name = list.get(i).has("evidenceIds") ? "observedFacts" : "hypotheses";
                check.accept(name + "[" + i + "]", list.get(i));
            }
        }

        private Set<Item> claim(String place, String text, JsonNode ids, String idsPlace, boolean quotes) {
            var named = items(ids, idsPlace);
            sure(place, text);
            if (quotes) {
                quoted(place, text, named);
            }
            return named;
        }

        private Set<Item> items(JsonNode ids, String place) {
            Set<Item> found = new HashSet<>();
            for (JsonNode id : ids) {
                Item item = known.get(id.asString());
                if (item == null) {
                    problems.add(place + ": " + id.asString() + " is not in the evidence");
                } else {
                    found.add(item);
                }
            }
            return found;
        }

        private void notOnlyTheModel(String place, Set<Item> named) {
            if (!named.isEmpty() && named.stream().allMatch(i -> i.source().equals("MODEL"))) {
                problems.add(place + ": a model suggestion alone proves nothing");
            }
        }

        private void sure(String place, String text) {
            if (CERTAIN.matcher(QUOTE.matcher(text).replaceAll(" ")).find()) {
                problems.add(place + ": nothing may be called a root cause, confirmed or proven");
            }
        }

        private void quoted(String place, String text, Set<Item> named) {
            var quotes = QUOTE.matcher(text);
            while (quotes.find()) {
                String quote = plain(quotes.group(1));
                if (named.stream().noneMatch(i -> plain(i.text()).contains(quote))) {
                    problems.add(place + ": a quote does not stand in the evidence it names");
                    return;
                }
            }
        }

        private static String plain(String text) {
            return text.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").replaceAll("[.,;:!?…]+$", "").strip();
        }
    }
}
