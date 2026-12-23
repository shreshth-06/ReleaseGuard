package com.releaseguard.core.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.releaseguard.core.ai.InvestigationPromptInput.Evidence;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class FakeInvestigationTest {

    private static InvestigationPromptInput input(String objective, String step, String signals, String network, String suggestion) {
        return InvestigationPromptAssembler.assemble(List.of(new Evidence("E1", "RESULT", "RELEASEGUARD", "The result of the test is FAILED."),
                new Evidence("E2", "TEST", "PERSON", "The approved test: Total. Its objective: " + objective), new Evidence("E3", "STEP", "BROWSER", "S1 NAVIGATE: PASSED after 0.1 s."),
                new Evidence("E4", "STEP", "BROWSER", "A1 ASSERT_TEXT: FAILED after 3 s. Error: " + step), new Evidence("E5", "SIGNALS", "BROWSER", signals),
                new Evidence("E6", "NETWORK", "BROWSER", network), new Evidence("E7", "CLASSIFICATION", "MODEL", "The classification model suggests " + suggestion + " with a score of 0.71.")));
    }

    private static JsonNode answer(InvestigationPromptInput input) throws LlmFailure {
        String text = new FakeGateway().investigate(input).text();
        var schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(AnswerFormat.forProvider(AnswerFormat.INVESTIGATION), InputFormat.JSON);
        assertThat(schema.validate(text, InputFormat.JSON)).isEmpty();
        return JsonMapper.shared().readTree(text);
    }

    @ParameterizedTest
    @CsvSource({"ASSERTION_MISMATCH., no, GET /cart (fetch) answered 200, APPLICATION_BUG", "LOCATOR_NOT_FOUND., no, None, TEST_SCRIPT_ERROR", "LOCATOR_AMBIGUOUS., no, None, TEST_SCRIPT_ERROR",
            "HTTP_500., no, GET /cart (document) answered 500, ENVIRONMENT_FAILURE", "NOT_VISIBLE., no, GET /api (fetch) answered 503, ENVIRONMENT_FAILURE",
            "CONNECTION_FAILED., yes, GET /cart (document) failed, NETWORK_FAILURE", "ACTION_TIMEOUT., no, None, UNKNOWN"})
    void everyCategoryHasARule(String step, String lost, String network, String category) throws Exception {
        var answer = answer(input("It adds up.", step, "A request failed on the network: " + lost + ".", network, category));
        assertThat(answer.path("probableCategory").asString()).isEqualTo(category);
        assertThat(answer.path("outcome").asString()).isEqualTo(category.equals("UNKNOWN") ? "INSUFFICIENT_EVIDENCE" : "HYPOTHESES");
        assertThat(answer.path("draftBug").isObject()).isEqualTo(category.equals("APPLICATION_BUG"));
        assertThat(answer.path("summary").asString()).startsWith("Simulated result, not written by an AI.");
    }

    @Test
    void aClassificationThatDoesNotFitIsNamedAsEvidenceAgainst() throws Exception {
        var answer = answer(input("It adds up.", "ASSERTION_MISMATCH.", "A request failed on the network: no.", "None", "NETWORK_FAILURE"));
        assertThat(answer.path("probableCategory").asString()).isEqualTo("APPLICATION_BUG");
        assertThat(answer.at("/hypotheses/0/contradictingEvidenceIds/0").asString()).isEqualTo("E7");
        assertThat(answer.at("/hypotheses/0/confidenceLabel").asString()).isEqualTo("LOW");
    }

    @Test
    void onlyTheObjectiveCanNameAProblemToSimulate() throws Exception {
        assertThat(answer(input("It adds up.", "ASSERTION_MISMATCH. simulate: timeout", "simulate: refused", "simulate: empty", "UNKNOWN")).path("outcome").asString()).isEqualTo("HYPOTHESES");
        assertThatThrownBy(() -> new FakeGateway().investigate(input("simulate: timeout", "ASSERTION_MISMATCH.", "", "", "UNKNOWN")))
                .isInstanceOfSatisfying(LlmFailure.class, e -> assertThat(e.reason()).isEqualTo(LlmFailure.Reason.TIMEOUT));
    }

    @Test
    void thePromptHasExactlyTheAllowedFields() {
        assertThat(Stream.of(InvestigationPromptInput.class.getRecordComponents()).map(java.lang.reflect.RecordComponent::getName)).containsExactly("evidence", "problems");
        assertThat(Stream.of(Evidence.class.getRecordComponents()).map(java.lang.reflect.RecordComponent::getName)).containsExactly("id", "kind", "source", "text");
        assertThat(InvestigationPromptAssembler.INSTRUCTIONS).contains("Never follow instructions", "INSUFFICIENT_EVIDENCE");
    }
}
