package com.releaseguard.worker.runs;

import static org.assertj.core.api.Assertions.assertThat;

import com.releaseguard.worker.browser.CaseRunner;
import com.releaseguard.worker.browser.TargetGuard;
import com.releaseguard.worker.messaging.EventContracts;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Tag("browser")
class KnownTestsTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path FOLDER = Path.of("/app/buggyshop");
    private static final List<JsonNode> DEFECTS = read("defects.json").valueStream().toList();
    private static final EventContracts CONTRACTS = new EventContracts();

    private static JsonNode read(String file) {
        try {
            return JSON.readTree(Files.readString(FOLDER.resolve(file)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private record Test_(String name, int attempt, CaseRunner.Result result, List<Map<String, Object>> files) {
    }

    private static final class Run implements RunExecutor.Reporter {
        private final List<Test_> tests = Collections.synchronizedList(new ArrayList<>());
        private final Map<String, byte[]> stored = new ConcurrentHashMap<>();
        private final Map<String, String> names = new ConcurrentHashMap<>();
        private String status;
        private String code;
        private String build;
        private Map<String, Integer> counts;
        private Runnable onStep = () -> {
        };

        @Override
        public void started() {
        }

        @Override
        public void step(String versionId, int attempt, CaseRunner.StepResult step) {
            onStep.run();
        }

        @Override
        public void test(JsonNode test, int attempt, CaseRunner.Result result, List<Map<String, Object>> artifacts) {
            tests.add(new Test_(names.get(test.get("testCaseVersionId").asString()), attempt, result, artifacts));
        }

        @Override
        public void completed(String status, java.time.Instant startedAt, Map<String, Integer> counts, int attempts, String errorCode, String buildLabel) {
            this.status = status;
            this.code = errorCode;
            this.build = buildLabel;
            this.counts = counts;
        }
    }

    private static Run run(String shop, List<String> tests, int retries, int seconds, boolean storage, RunExecutor.Stop stop, Run run) {
        String origin = "http://" + shop + ":3001";
        ObjectNode payload = JSON.createObjectNode().put("runId", UUID.randomUUID().toString()).put("overallTimeoutSeconds", seconds).put("stepTimeoutSeconds", 15).put("retryCount", retries)
                .put("captureScreenshots", true).put("captureTrace", true).put("captureConsoleNetworkSummary", true);
        payload.set("environment", JSON.readTree("{\"baseUrl\":\"" + origin + "\",\"healthCheckPath\":\"/health\",\"allowedRoutePrefixes\":[\"/login\",\"/register\",\"/products\",\"/cart\",\"/checkout\"],"
                + "\"dataRefs\":{\"QA_EMAIL\":\"env:RG_QA_EMAIL\",\"QA_PASSWORD\":\"env:RG_QA_PASSWORD\"}}"));
        var list = payload.putArray("testCases");
        for (String name : tests) {
            String id = UUID.randomUUID().toString();
            run.names.put(id, name);
            list.addObject().put("testCaseVersionId", id).put("testCaseId", id).set("plan", read("known-tests/" + name + ".json"));
        }
        var store = new EvidenceStore(URI.create("http://unused"), "b", "", "") {
            @Override
            public boolean put(String key, String contentType, byte[] content, String sha256) {
                return storage && run.stored.put(key, content) == null;
            }
        };
        new RunExecutor(new TargetGuard(origin, shop, java.net.InetAddress::getAllByName), new EvidenceKeeper(store), System::getenv).execute("w", payload, run, stop);
        return run;
    }

    private static Run run(String shop, List<String> tests, int retries) {
        return run(shop, tests, retries, 300, true, new RunExecutor.Stop(), new Run());
    }

    static Stream<String> shops() {
        return Stream.concat(Stream.of("none"), DEFECTS.stream().map(d -> d.get("id").asString())).filter(d -> !d.equals("BUG-08"));
    }

    @ParameterizedTest
    @Execution(ExecutionMode.CONCURRENT)
    @MethodSource("shops")
    void knownTestsFailOnlyBecauseOfTheirDefect(String active) throws Exception {
        List<String> tests = new ArrayList<>(DEFECTS.stream().map(d -> d.get("id").asString()).toList());
        if (active.equals("none")) {
            tests.addAll(List.of("healthy-invalid-coupon", "healthy-purchase", "healthy-sign-in"));
        }
        Run run = run("shop-" + active.toLowerCase(java.util.Locale.ROOT), tests, 0);
        assertThat(run.tests).hasSameSizeAs(tests);
        for (Test_ t : run.tests) {
            var failed = t.result().steps().stream().filter(s -> !s.status().equals("PASSED")).findFirst();
            if (t.name().equals(active)) {
                JsonNode defect = DEFECTS.stream().filter(d -> d.get("id").asString().equals(active)).findFirst().orElseThrow();
                assertThat(failed).as(t.name()).hasValueSatisfying(s -> {
                    assertThat(s.stepKey()).isEqualTo(defect.get("failsAt").asString());
                    assertThat(s.status()).isEqualTo("FAILED");
                });
                assertThat(t.result().status()).isEqualTo("FAILED");
            } else {
                assertThat(failed).as(t.name() + " with " + active).isEmpty();
            }
            assertThat(t.files()).allSatisfy(f -> {
                assertThat(CONTRACTS.violations("json-schema/artifact-metadata.v1", JSON.writeValueAsString(f))).isEmpty();
                assertThat(f.get("state")).as(f.toString()).isIn("STORED", "NOT_CAPTURED");
            });
            assertThat(t.files()).filteredOn(f -> "STORED".equals(f.get("state"))).extracting(f -> f.get("type"))
                    .contains("TRACE_ZIP", "CONSOLE_LOG", "NETWORK_SUMMARY");
            boolean signIn = t.name().equals("BUG-02") && !active.equals("BUG-02");
            assertThat(t.files()).filteredOn(f -> "SCREENSHOT".equals(f.get("type"))).isNotEmpty()
                    .allSatisfy(f -> assertThat(f.get("reasonCode")).as(t.name()).isEqualTo(signIn ? "SIGN_IN_PHASE" : null));
        }
        assertThat(run.status).isEqualTo(active.equals("none") ? "PASSED" : "FAILED");
        assertThat(run.build).isEqualTo("1.0.0+" + active);
        assertThat(run.counts).containsEntry("failed", active.equals("none") ? 0 : 1).containsEntry("passed", active.equals("none") ? tests.size() : tests.size() - 1);
        String password = System.getenv("RG_QA_PASSWORD");
        run.stored.forEach((key, content) -> assertThat(new String(content, StandardCharsets.ISO_8859_1)).as(key).doesNotContain(password));
    }

    @Test
    @Execution(ExecutionMode.CONCURRENT)
    void anIntermittentDefectPassesOnARetry() {
        List<String> first = new ArrayList<>();
        boolean recovered = false;
        for (int i = 0; i < 5 && !recovered; i++) {
            Run run = run("shop-bug-08", List.of("BUG-08"), 3);
            first.addAll(run.tests.stream().map(t -> t.result().status()).toList());
            recovered = run.status.equals("PASSED") && run.tests.size() > 1;
        }
        assertThat(recovered).as(first.toString()).isTrue();
    }

    @Test
    @Execution(ExecutionMode.CONCURRENT)
    void aStorageProblemNeverChangesAResult() {
        Run run = run("shop-none", List.of("healthy-sign-in"), 0, 60, false, new RunExecutor.Stop(), new Run());
        assertThat(run.status).isEqualTo("PASSED");
        assertThat(run.tests.getFirst().files()).filteredOn(f -> f.get("state").equals("UPLOAD_FAILED")).isNotEmpty().allSatisfy(f -> {
            assertThat(f).containsEntry("reasonCode", "STORAGE_UNAVAILABLE").doesNotContainKey("objectKey");
            assertThat(CONTRACTS.violations("json-schema/artifact-metadata.v1", JSON.writeValueAsString(f))).isEmpty();
        });
    }

    @Test
    @Execution(ExecutionMode.CONCURRENT)
    void cancellingKeepsWhatWasDone() {
        var stop = new RunExecutor.Stop();
        var run = new Run();
        run.onStep = () -> {
            if (run.tests.size() == 1) {
                stop.now("CANCELLED");
            }
        };
        run("shop-none", List.of("healthy-sign-in", "healthy-purchase", "BUG-01"), 2, 120, true, stop, run);
        assertThat(run.status).isEqualTo("CANCELLED");
        assertThat(run.code).isNull();
        assertThat(run.tests.stream().map(t -> t.result().status())).containsExactly("PASSED", "CANCELLED");
        assertThat(run.counts).containsEntry("passed", 1).containsEntry("cancelled", 2);
    }

    @Test
    @Execution(ExecutionMode.CONCURRENT)
    void theTimeLimitEndsTheRunAndSkipsTheRest() {
        Run run = run("shop-none", List.of("healthy-purchase", "healthy-sign-in"), 2, 3, true, new RunExecutor.Stop(), new Run());
        assertThat(run.status).isEqualTo("TIMED_OUT");
        assertThat(run.counts.values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(2);
        assertThat(run.counts.get("skipped")).isPositive();
    }

    @Test
    @Execution(ExecutionMode.CONCURRENT)
    void aShopThatIsDownIsAnErrorAndNoTestFails() {
        Run run = run("shop-none-missing", List.of("healthy-sign-in"), 0);
        assertThat(run.status).isEqualTo("ERROR");
        assertThat(run.code).isEqualTo("HOST_NOT_FOUND");
        assertThat(run.tests).isEmpty();
        assertThat(run.counts).containsEntry("skipped", 1);
    }
}
