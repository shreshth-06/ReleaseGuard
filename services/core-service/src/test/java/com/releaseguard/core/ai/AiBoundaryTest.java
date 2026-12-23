package com.releaseguard.core.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class AiBoundaryTest {

    private static final Path SOURCES = Path.of("src/main/java/com/releaseguard/core");
    private static final Pattern IMPORT = Pattern.compile("^import (?:static )?([\\w.]+);", Pattern.MULTILINE);
    private static final Pattern REACHES_OUT = Pattern.compile(
            "java\\.net\\.http|java\\.sql|HttpClient\\b|RestClient|WebClient|JdbcClient|java\\.nio\\.file|java\\.io\\.File|System\\.getenv|buildLabel|build_label|healthPath");

    private static Map<String, String> sources() throws IOException {
        Map<String, String> found = new TreeMap<>();
        try (var files = Files.walk(SOURCES)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                found.put(SOURCES.relativize(file).toString(), Files.readString(file));
            }
        }
        return found;
    }

    @Test
    void promptCodeCannotReachTheRestOfCoreTheDatabaseFilesOrTheNetwork() throws IOException {
        var ai = new TreeMap<>(sources());
        ai.keySet().removeIf(name -> !name.startsWith("ai/"));
        assertThat(ai).hasSizeGreaterThan(7);
        ai.forEach((name, text) -> {
            assertThat(IMPORT.matcher(text).results().map(m -> m.group(1))).as(name).allMatch(i -> i.startsWith("com.releaseguard.core.ai.")
                    || i.startsWith("java.util.") || i.startsWith("java.time.") || i.startsWith("java.math.") || i.startsWith("tools.jackson.")
                    || i.startsWith("org.slf4j.") || i.startsWith("org.springframework.boot.context.properties.") || i.startsWith("org.springframework.context.annotation.")
                    || name.equals("ai/AnswerFormat.java") && (i.startsWith("java.io.") || i.equals("java.nio.charset.StandardCharsets") || i.equals("org.springframework.core.io.ClassPathResource"))
                    || name.equals("ai/OpenAiGateway.java") && (i.startsWith("com.openai.errors.") || i.startsWith("org.springframework.ai.") || i.equals("java.io.InterruptedIOException") || i.equals("java.net.URI")));
            assertThat(REACHES_OUT.matcher(text).find()).as(name).isFalse();
        });
    }

    @Test
    void anInvestigationCannotReachTestsRunsOrTheNetwork() throws IOException {
        sources().forEach((name, text) -> {
            if (name.startsWith("investigation/") || name.startsWith("aicall/")) {
                assertThat(IMPORT.matcher(text).results().map(m -> m.group(1))).as(name).noneMatch(i -> i.startsWith("com.releaseguard.core.run.") && !i.startsWith("com.releaseguard.core.run.FailedResults")
                        || i.startsWith("com.releaseguard.core.testcase.") || i.startsWith("com.releaseguard.core.bug.") || i.contains("Outbox") || i.startsWith("java.net.") || i.startsWith("org.springframework.kafka."));
                assertThat(text).as(name).doesNotContain("ProcessBuilder", "Runtime.getRuntime", "@Tool", "ToolCallback");
            }
            if (name.equals("run/FailedResults.java")) {
                assertThat(text).doesNotContain("INSERT ", "UPDATE ", "DELETE ");
            }
        });
    }

    @Test
    void testGenerationCannotReadRunsInvestigationsOrBugs() throws IOException {
        var generation = new TreeMap<>(sources());
        generation.keySet().removeIf(name -> !name.startsWith("generation/"));
        assertThat(generation).hasSizeGreaterThan(4);
        generation.forEach((name, text) -> {
            assertThat(IMPORT.matcher(text).results().map(m -> m.group(1))).as(name).noneMatch(i -> i.matches("com\\.releaseguard\\.core\\.(run|bug|investigation)\\..*"));
            assertThat(text).as(name).doesNotContain("bug_reports", "bug_notes", "FROM investigations", "test_runs", "test_run_cases", "test_step_results", "failure_classifications");
        });
    }

    @Test
    void theRuleNoticesAForbiddenImport() {
        assertThat(REACHES_OUT.matcher("var label = snapshot.buildLabel();").find()).isTrue();
        assertThat(REACHES_OUT.matcher("java.net.http.HttpClient.newHttpClient()").find()).isTrue();
    }

    @Test
    void onlyTheAssemblerMakesAPromptAndOnlyOneClassKnowsTheProvider() throws IOException {
        sources().forEach((name, text) -> {
            if (!name.equals("ai/GenerationPromptAssembler.java")) {
                assertThat(text).as(name).doesNotContain("new GenerationPromptInput(");
            }
            if (!name.equals("ai/InvestigationPromptAssembler.java")) {
                assertThat(text).as(name).doesNotContain("new InvestigationPromptInput(");
            }
            if (!name.equals("ai/OpenAiGateway.java")) {
                assertThat(text).as(name).doesNotContain("org.springframework.ai", "com.openai.");
            }
            assertThat(text).as(name).doesNotContain("gpt-");
        });
    }
}
