package com.releaseguard.core.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.releaseguard.core.FakeOpenAi;
import com.releaseguard.core.ai.GenerationPromptInput.Criterion;
import com.releaseguard.core.ai.GenerationPromptInput.Element;
import com.releaseguard.core.ai.LlmFailure.Reason;
import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class AiGatewayTest {

    private static final String KEY = "synthetic-key-for-tests";
    private static final GenerationPromptInput INPUT = GenerationPromptAssembler.assemble("Sign in", "A shopper signs in.",
            List.of(new Criterion("AC-01", "Valid details work.")), List.of("FUNCTIONAL", "NEGATIVE"), 3, 5, "", List.of("/login"), List.of("QA_EMAIL"),
            List.of(new Element("EL-1001", "/login", "anonymous", "textbox", "Email", null), new Element("EL-1003", "/login", "anonymous", "button", "Sign in", null)));
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static FakeOpenAi server;

    @BeforeAll
    static void start() {
        server = new FakeOpenAi();
    }

    @AfterAll
    static void stop() {
        server.close();
    }

    private static LlmSettings settings(String provider, String key, String model, String address) {
        return new LlmSettings(provider, 5, 16_000, 60_000, 10, 50, 1, 1, 12, 6_000, new LlmSettings.OpenAi(key, model, "none", address, null, null));
    }

    private static LlmGateway openai() {
        return LlmConfig.choose(settings("openai", KEY, "gpt-6-luna", server.address()));
    }

    @Test
    void theRequestFollowsTheResponsesApiAndOffersNoTools() throws Exception {
        server.answers("success");
        var answer = openai().generateTests(INPUT);
        assertThat(answer.requestId()).isEqualTo("req_synthetic");
        assertThat(answer.inputTokens()).isEqualTo(1234);
        assertThat(answer.outputTokens()).isEqualTo(567);
        assertThat(JSON.readTree(answer.text()).path("proposedTests")).hasSize(1);

        var request = server.requests.getFirst();
        assertThat(request.method() + " " + request.path()).isEqualTo("POST /v1/responses");
        assertThat(request.headers().get("Authorization")).containsExactly("Bearer " + KEY);
        JsonNode body = request.body();
        assertThat(body.path("model").asString()).isEqualTo("gpt-6-luna");
        assertThat(body.path("max_output_tokens").asInt()).isEqualTo(16_000);
        assertThat(body.at("/reasoning/effort").asString()).isEqualTo("none");
        assertThat(body.path("store").asBoolean(true)).isFalse();
        assertThat(body.at("/text/format/type").asString()).isEqualTo("json_schema");
        assertThat(body.at("/text/format/strict").asBoolean()).isTrue();
        assertThat(body.at("/text/format/schema/properties/proposedTests/maxItems").asInt()).isEqualTo(12);
        assertThat(body.path("tools")).isEmpty();
        assertThat(body.toString()).doesNotContain(KEY);
        assertThat(request.prompt()).isEqualTo(GenerationPromptAssembler.render(INPUT));
    }

    @ParameterizedTest
    @CsvSource({"rate-limited, RATE_LIMITED", "quota, QUOTA_EXCEEDED", "server-error, PROVIDER_ERROR", "wrong-key, KEY_REFUSED", "refused, REFUSED",
            "cut-off, CUT_OFF", "timeout, TIMEOUT"})
    void everyFailureHasASafeReasonAndIsNotRetriedHere(String fixture, Reason reason) {
        server.answers(fixture);
        var failure = catchThrowableOfType(LlmFailure.class, () -> openai().generateTests(INPUT));
        assertThat(failure.reason()).isEqualTo(reason);
        assertThat(failure).hasMessage(reason.name()).hasNoCause();
        assertThat(server.requests).hasSize(1);
        if (fixture.equals("rate-limited")) {
            assertThat(failure.retryAfter()).isEqualTo(Duration.ofSeconds(1));
        }
        if (Set.of("refused", "cut-off").contains(fixture)) {
            assertThat(failure.usage().inputTokens()).as("an unusable answer costs money too").isEqualTo(1234);
        }
    }

    @Test
    void anEmptyAnswerIsHandedOnForValidation() throws Exception {
        server.answers("empty");
        assertThat(openai().generateTests(INPUT).text()).isNullOrEmpty();
    }

    @Test
    void anAddressThatCannotBeReachedIsNotATimeout() throws Exception {
        int port;
        try (var socket = new java.net.ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        var gateway = LlmConfig.choose(settings("openai", KEY, "gpt-6-luna", "http://127.0.0.1:" + port + "/v1"));
        assertThat(catchThrowableOfType(LlmFailure.class, () -> gateway.generateTests(INPUT)).reason()).isEqualTo(Reason.UNREACHABLE);
    }

    @Test
    void openAiModeNeverStartsWithoutItsSettingsAndNeverFallsBack() {
        assertThatThrownBy(() -> LlmConfig.choose(settings("openai", "", "gpt-6-luna", server.address()))).hasMessageContaining("OPENAI_API_KEY is not set");
        assertThatThrownBy(() -> LlmConfig.choose(settings("openai", KEY, "", server.address()))).hasMessageContaining("OPENAI_MODEL is not set")
                .message().doesNotContain(KEY);
        assertThatThrownBy(() -> LlmConfig.choose(settings("openai", KEY, "gpt-6-luna", "http://api.openai.com/v1"))).hasMessageContaining("https");
        assertThatThrownBy(() -> LlmConfig.choose(settings("other", KEY, "m", server.address()))).hasMessageContaining("fake or openai");
        assertThat(settings("openai", KEY, "m", server.address()).toString()).doesNotContain(KEY);
    }

    @Test
    void fakeModeIgnoresAKeyAndNeedsNone() throws Exception {
        server.answers();
        for (String key : List.of("", KEY)) {
            var fake = LlmConfig.choose(settings("fake", key, "gpt-6-luna", server.address()));
            assertThat(fake).isInstanceOf(FakeGateway.class);
            assertThat(fake.simulated()).isTrue();
            assertThat(fake.model()).isEqualTo("simulated");
            assertThat(fake.generateTests(INPUT)).isEqualTo(fake.generateTests(INPUT));
        }
        assertThat(server.requests).isEmpty();
    }

    @Test
    void testsCannotLookUpTheRealProvider() {
        assertThatThrownBy(() -> InetAddress.getByName("api.openai.com")).isInstanceOf(UnknownHostException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "simulate: ambiguous", "simulate: unknown-element", "Simulate: SUCCESS", "simulate: something-else"})
    void simulatedAnswersFollowTheSameSchemaAsRealOnes(String guidance) throws Exception {
        String text = new FakeGateway().generateTests(withGuidance(guidance)).text();
        var schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(AnswerFormat.forProvider(AnswerFormat.TESTS), InputFormat.JSON);
        assertThat(schema.validate(text, InputFormat.JSON)).isEmpty();
        assertThat(JSON.readTree(text).path("proposedTests")).hasSize(3).allMatch(t -> t.path("title").asString().startsWith("Simulated "));
    }

    private static GenerationPromptInput withGuidance(String guidance) {
        return GenerationPromptAssembler.assemble(INPUT.requirementTitle(), INPUT.requirementText(), INPUT.criteria(), INPUT.focus(), INPUT.minimumTests(),
                INPUT.maximumTests(), guidance, INPUT.pages(), INPUT.dataReferences(), INPUT.elements());
    }

    @ParameterizedTest
    @ValueSource(strings = {AnswerFormat.TESTS, AnswerFormat.INVESTIGATION})
    void theSchemaKeepsToTheRulesOfStrictMode(String format) {
        JsonNode schema = JSON.readTree(AnswerFormat.forProvider(format));
        assertThat(schema.path("type").asString()).isEqualTo("object");
        assertThat(schema.path("proposedTests").isMissingNode()).isTrue();
        strict(schema, 0);
    }

    private static void strict(JsonNode node, int depth) {
        assertThat(depth).isLessThan(40);
        if (node.isObject()) {
            if (node.path("properties").isObject()) {
                assertThat(node.path("additionalProperties").isBoolean() && !node.path("additionalProperties").asBoolean()).as("closed: " + node).isTrue();
                assertThat(node.path("required").valueStream().map(JsonNode::asString)).containsExactlyInAnyOrderElementsOf(node.path("properties").propertyNames());
            }
            for (String unsupported : List.of("oneOf", "allOf", "not", "if", "then", "patternProperties", "uniqueItems", "const", "$schema", "$id")) {
                assertThat(node.has(unsupported)).as(unsupported).isFalse();
            }
        }
        node.valueStream().forEach(child -> strict(child, depth + 1));
    }

    @Test
    void thePromptHasExactlyTheAllowedFields() {
        assertThat(Stream.of(GenerationPromptInput.class.getRecordComponents()).map(RecordComponent::getName)).containsExactly("requirementTitle",
                "requirementText", "criteria", "focus", "minimumTests", "maximumTests", "guidance", "pages", "dataReferences", "elements", "problems");
        assertThat(Stream.of(Element.class.getRecordComponents()).map(RecordComponent::getName)).containsExactly("key", "page", "state", "role", "name", "text");
        assertThat(Stream.of(Criterion.class.getRecordComponents()).map(RecordComponent::getName)).containsExactly("id", "text");
        assertThat(JSON.readTree(GenerationPromptAssembler.render(INPUT)).size()).isEqualTo(11);
    }

    @Test
    void aWrongModelSettingStopsTheStart() {
        assertThatThrownBy(() -> LlmConfig.choose(new LlmSettings("openai", 45, 16_000, 60_000, 10, 50, 1, 1, 12, 6_000,
                new LlmSettings.OpenAi(KEY, "m", "extreme", server.address(), null, null)))).hasMessageContaining("OPENAI_REASONING_EFFORT");
        assertThatThrownBy(() -> new LlmSettings("fake", 121, 16_000, 60_000, 10, 50, 1, 1, 12, 6_000, null)).hasMessageContaining("LLM_TIMEOUT_SECONDS");
        assertThatThrownBy(() -> new LlmSettings("fake", 45, 100, 60_000, 10, 50, 1, 1, 12, 6_000, null)).hasMessageContaining("LLM_MAX_OUTPUT_TOKENS");
        assertThatThrownBy(() -> new LlmSettings("fake", 45, 16_000, 60_000, 10, 50, 1, 1, 13, 6_000, null)).hasMessageContaining("LLM_MAX_TESTS");
    }

    @Test
    void noTemperatureIsSent() throws Exception {
        server.answers("success");
        openai().generateTests(INPUT);
        assertThat(server.requests.getLast().body().has("temperature")).isFalse();
        assertThat(server.requests.getLast().body().has("top_p")).isFalse();
    }

    @Test
    void theCostIsAnEstimateOnlyWhenPricesAreKnown() {
        var priced = new LlmSettings("openai", 45, 16_000, 60_000, 10, 50, 1, 1, 12, 6_000, new LlmSettings.OpenAi(KEY, "m", "none", "https://x", new BigDecimal("0.10"), new BigDecimal("0.50")));
        assertThat(priced.cost(1234, 567)).isEqualByComparingTo("0.000407");
        assertThat(priced.cost(null, 5)).isNull();
        assertThat(settings("openai", KEY, "m", "https://x").cost(1, 1)).isNull();
        assertThatThrownBy(() -> new LlmSettings("fake", 45, 16_000, 60_000, 10, 50, 1, 1, 12, 100, null)).hasMessageContaining("LLM_INVESTIGATION_MAX_OUTPUT_TOKENS");
        assertThatThrownBy(() -> new LlmSettings("fake", 45, 16_000, 100, 10, 50, 1, 1, 12, 6_000, null)).hasMessageContaining("LLM_MAX_INPUT_SIZE");
        assertThatThrownBy(() -> new LlmSettings("fake", 45, 16_000, 60_000, 10, 50, 2, 1, 12, 6_000, null)).hasMessageContaining("LLM_MAX_RETRIES");
        assertThat(priced.range(5, 8)).containsExactly(5, 8);
        var small = new LlmSettings("fake", 45, 16_000, 60_000, 10, 50, 0, 0, 2, 6_000, null);
        assertThat(small.range(3, 5)).containsExactly(1, 2);
        assertThat(new LlmSettings("fake", 45, 16_000, 60_000, 10, 50, 1, 1, 4, 6_000, null).range(3, 5)).containsExactly(3, 4);
    }
}
