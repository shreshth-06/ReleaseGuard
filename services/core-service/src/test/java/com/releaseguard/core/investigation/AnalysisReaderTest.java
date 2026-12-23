package com.releaseguard.core.investigation;

import static org.assertj.core.api.Assertions.assertThat;

import com.releaseguard.core.messaging.EventContracts;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class AnalysisReaderTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<Item> EVIDENCE = List.of(new Item("E1", "RESULT", "RELEASEGUARD", "The result of the test is FAILED after 1 try.", null),
            new Item("E2", "STEP", "BROWSER", "A1 ASSERT_TEXT: FAILED. Expected: Says “$90.00” Observed: $100.00", null),
            new Item("E3", "CLASSIFICATION", "MODEL", "The classification model suggests NETWORK_FAILURE with a score of 0.80.", null));
    private static final String GOOD = """
            {"outcome":"HYPOTHESES","summary":"The total was not what the test expected.","summaryEvidenceIds":["E1","E2"],
             "observedFacts":[{"text":"The page showed “$100.00”.","evidenceIds":["E2"]}],"probableCategory":"APPLICATION_BUG",
             "hypotheses":[{"text":"The discount may not be applied.","confidenceLabel":"MEDIUM","supportingEvidenceIds":["E2"],"contradictingEvidenceIds":["E3"],"unknowns":["The price rules."]}],
             "recommendedChecks":["Apply the coupon by hand."],"limitations":["No source code was seen."],
             "draftBug":{"title":"Coupon does not change the total","observedBehaviour":"The total stays at “$100.00”.","expectedBehaviour":"The total is $90.00.","evidenceIds":["E2"]}}""";

    private final AnalysisReader reader = new AnalysisReader(new EventContracts());

    private static ObjectNode good() {
        return (ObjectNode) JSON.readTree(GOOD);
    }

    @Test
    void aGroundedAnswerIsKeptAsItIs() {
        var read = reader.read(GOOD, EVIDENCE);
        assertThat(read.problems()).isEmpty();
        assertThat(read.value().path("schemaVersion").asInt()).isEqualTo(1);
        assertThat(read.value().path("regressionSuggestions")).isEmpty();
        good().properties().forEach(p -> assertThat(read.value().path(p.getKey())).isEqualTo(p.getValue()));
    }

    @Test
    void insufficientEvidenceIsAGoodAnswer() {
        var answer = good();
        answer.put("outcome", "INSUFFICIENT_EVIDENCE").put("probableCategory", "UNKNOWN").putNull("draftBug").putArray("hypotheses");
        assertThat(reader.read(answer.toString(), EVIDENCE).problems()).isEmpty();
    }

    private static Arguments bad(String name, String place, Consumer<ObjectNode> change) {
        return Arguments.of(name, place, change);
    }

    private static ArrayNode ids(JsonNode of, String field) {
        return ((ObjectNode) of).putArray(field);
    }

    static Stream<Arguments> badAnswers() {
        return Stream.of(
                bad("unknown ID in the summary", "summaryEvidenceIds: E9", a -> ids(a, "summaryEvidenceIds").add("E9")),
                bad("unknown ID beside a known one", "observedFacts[0].evidenceIds: E4", a -> ((ArrayNode) a.at("/observedFacts/0/evidenceIds")).add("E4")),
                bad("unknown ID in support", "hypotheses[0].supportingEvidenceIds: E77", a -> ids(a.at("/hypotheses/0"), "supportingEvidenceIds").add("E77")),
                bad("unknown ID against", "hypotheses[0].contradictingEvidenceIds: E0", a -> ids(a.at("/hypotheses/0"), "contradictingEvidenceIds").add("E0")),
                bad("unknown ID in the bug", "draftBug.evidenceIds: E12", a -> ids(a.path("draftBug"), "evidenceIds").add("E12")),
                bad("a fact without evidence", "observedFacts", a -> ids(a.at("/observedFacts/0"), "evidenceIds")),
                bad("a fact that only a model says", "observedFacts[0]: a model", a -> {
                    ((ObjectNode) a.at("/observedFacts/0")).put("text", "It was the network.");
                    ids(a.at("/observedFacts/0"), "evidenceIds").add("E3");
                }),
                bad("a hypothesis that rests on a model", "hypotheses[0]: a model", a -> {
                    ids(a.at("/hypotheses/0"), "supportingEvidenceIds").add("E3");
                    ids(a.at("/hypotheses/0"), "contradictingEvidenceIds");
                }),
                bad("for and against at once", "hypotheses[0]: the same", a -> ids(a.at("/hypotheses/0"), "contradictingEvidenceIds").add("E2")),
                bad("an invented quote", "observedFacts[0].text: a quote", a -> ((ObjectNode) a.at("/observedFacts/0")).put("text", "The log says \"NullPointerException in Cart.java\".")),
                bad("a quote from other evidence", "observedFacts[0].text: a quote", a -> ids(a.at("/observedFacts/0"), "evidenceIds").add("E1")),
                bad("an invented quote in the bug", "draftBug.observedBehaviour: a quote", a -> ((ObjectNode) a.path("draftBug")).put("observedBehaviour", "The page says “Server exploded”.")),
                bad("insufficient with a category", "outcome: INSUFFICIENT", a -> a.put("outcome", "INSUFFICIENT_EVIDENCE")),
                bad("hypotheses without one", "outcome: HYPOTHESES", a -> ids(a, "hypotheses")),
                bad("a bug for something else", "draftBug: only", a -> a.put("probableCategory", "TEST_SCRIPT_ERROR")),
                bad("a field of its own", "additionalProperties", a -> a.put("confirmed", true)),
                bad("flakiness", "probableCategory", a -> a.put("probableCategory", "FLAKY_TEST")),
                bad("a severity", "draftBug fails additionalProperties", a -> ((ObjectNode) a.path("draftBug")).put("severity", "CRITICAL")),
                bad("no limits named", "limitations", a -> ids(a, "limitations")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("badAnswers")
    void whatBreaksARuleIsRefused(String name, String place, Consumer<ObjectNode> change) {
        var answer = good();
        change.accept(answer);
        var read = reader.read(answer.toString(), EVIDENCE);
        assertThat(read.value()).isNull();
        assertThat(read.problems()).anyMatch(p -> p.contains(place));
    }

    @ParameterizedTest
    @ValueSource(strings = {"The root cause is the coupon code.", "This is a confirmed bug in the shop.", "The log proves that the total is wrong.", "It is definitely the price service.",
            "The cause has been confirmed by the test.", "Root-cause: the discount is missing."})
    void nothingMayBeCalledCertain(String text) {
        for (String at : List.of("", "/hypotheses/0", "/observedFacts/0")) {
            var answer = good();
            ((ObjectNode) answer.at(at)).put(at.isEmpty() ? "summary" : "text", text);
            assertThat(reader.read(answer.toString(), EVIDENCE).problems()).as(at).anyMatch(p -> p.contains("nothing may be called"));
        }
    }

    @Test
    void aPageMaySayConfirmed() {
        var evidence = List.of(EVIDENCE.get(0), new Item("E2", "STEP", "BROWSER", "Observed: Order confirmed. $100.00", null), EVIDENCE.get(2));
        var answer = good();
        ((ObjectNode) answer.at("/observedFacts/0")).put("text", "The page showed “Order confirmed” and then \"$100.00\".");
        assertThat(reader.read(answer.toString(), evidence).problems()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "The cart is broken.", "[]", "null", "{\"outcome\":\"HYPOTHESES\"", "```json\n{}\n```"})
    void whatIsNotAnAnswerIsRefused(String text) {
        assertThat(reader.read(text, EVIDENCE).value()).isNull();
        assertThat(reader.read(text, EVIDENCE).problems()).isNotEmpty();
    }

    @Test
    void nothingMayFollowAnAnswerOrStandInItTwice() {
        assertThat(reader.read(GOOD + " {\"approved\":true}", EVIDENCE).problems()).containsExactly("The answer was not valid JSON.");
        assertThat(reader.read(GOOD.replace("\"outcome\"", "\"outcome\":\"INSUFFICIENT_EVIDENCE\",\"outcome\""), EVIDENCE).problems()).containsExactly("The answer was not valid JSON.");
        assertThat(reader.read(" ".repeat(100_001), EVIDENCE).value()).isNull();
        assertThat(reader.read("{\"a\":\"" + "x".repeat(100_001) + "\"}", EVIDENCE).problems()).containsExactly("The answer was too long.");
    }

    @Test
    void theProblemsDoNotRepeatTheAnswer() {
        var answer = good();
        ((ObjectNode) answer.at("/observedFacts/0")).put("text", "The root cause is MARKER-TEXT and the page says “MARKER-QUOTE”.");
        assertThat(reader.read(answer.toString(), EVIDENCE).problems()).isNotEmpty().noneMatch(p -> p.contains("MARKER"));
    }
}
