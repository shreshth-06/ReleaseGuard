package com.releaseguard.core.aicall;

import com.releaseguard.core.ai.LlmFailure;
import com.releaseguard.core.ai.LlmGateway;
import com.releaseguard.core.ai.LlmSettings;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class AiCalls {

    public static final class Stop extends Exception {
        public Stop(String code) {
            super(code, null, false, false);
        }
    }

    public record Job(String useCase, UUID workspaceId, UUID generationJobId, UUID investigationId, UUID correlationId, String promptVersion) {
    }

    public record Read<T>(T value, List<String> problems) {
    }

    public interface Use<I, T> {

        boolean wanted();

        String render(I input);

        LlmGateway.Answer send(I input) throws LlmFailure;

        Read<T> read(String answer);

        I repair(I input, List<String> problems);
    }

    private static final Logger log = LoggerFactory.getLogger(AiCalls.class);
    private static final Duration SHORT_WAIT = Duration.ofSeconds(2);
    private static final Duration LONGEST_WAIT = Duration.ofSeconds(30);

    private final JdbcClient jdbc;
    private final LlmGateway ai;
    private final LlmSettings settings;
    private final LeakGuard guard;

    AiCalls(JdbcClient jdbc, LlmGateway ai, LlmSettings settings, LeakGuard guard) {
        this.jdbc = jdbc;
        this.ai = ai;
        this.settings = settings;
        this.guard = guard;
    }

    public Duration longest() {
        return settings.timeout().multipliedBy(3).plus(LONGEST_WAIT).plusSeconds(60);
    }

    public <I, T> Optional<T> ask(Job job, I first, String healthPath, String buildLabel, Use<I, T> use) throws Stop, InterruptedException {
        I input = first;
        int retries = settings.maxRetries();
        int repairs = settings.maxRepairs();
        while (true) {
            if (!use.wanted()) {
                return Optional.empty();
            }
            check(use.render(input), healthPath, buildLabel);
            LlmGateway.Answer answer;
            long start = System.nanoTime();
            try {
                answer = use.send(input);
            } catch (LlmFailure e) {
                record(job, e.usage(), e.reason().name(), start);
                Duration wait = e.retryAfter() == null ? SHORT_WAIT : e.retryAfter();
                if (!e.reason().passing || retries-- <= 0 || wait.compareTo(LONGEST_WAIT) > 0) {
                    throw new Stop("AI_" + e.reason().name());
                }
                Thread.sleep(wait);
                continue;
            }
            var read = use.read(answer.text());
            record(job, answer, read.problems().isEmpty() ? "ANSWERED" : "INVALID_ANSWER", start);
            if (read.problems().isEmpty()) {
                return Optional.of(read.value());
            }
            if (repairs-- <= 0) {
                throw new Stop("AI_INVALID_ANSWER");
            }
            input = use.repair(input, read.problems());
        }
    }

    private void check(String prompt, String healthPath, String buildLabel) throws Stop {
        if (prompt.length() > settings.maxInputSize()) {
            throw new Stop("PROMPT_TOO_LARGE");
        }
        var leak = guard.refuse(prompt, healthPath, buildLabel);
        if (leak.isPresent()) {
            throw new Stop(leak.get());
        }
    }

    private void record(Job job, LlmGateway.Answer usage, String outcome, long start) {
        long millis = (System.nanoTime() - start) / 1_000_000;
        jdbc.sql("""
                INSERT INTO ai_calls (id, workspace_id, generation_job_id, investigation_id, use_case, provider, model, simulated, prompt_version, request_id, input_tokens,
                    output_tokens, estimated_cost_usd, outcome, latency_ms, correlation_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(UUID.randomUUID(), job.workspaceId(), job.generationJobId(), job.investigationId(), job.useCase(), ai.provider(), ai.model(), ai.simulated(),
                        job.promptVersion(), usage.requestId(), usage.inputTokens(), usage.outputTokens(),
                        ai.simulated() ? null : settings.cost(usage.inputTokens(), usage.outputTokens()), outcome, millis, job.correlationId()).update();
        log.info("AI call: use={} provider={} model={} simulated={} requestId={} inputTokens={} outputTokens={} outcome={} ms={}", job.useCase(), ai.provider(), ai.model(),
                ai.simulated(), usage.requestId(), usage.inputTokens(), usage.outputTokens(), outcome, millis);
    }
}
