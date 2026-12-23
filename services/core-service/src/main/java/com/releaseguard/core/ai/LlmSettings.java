package com.releaseguard.core.ai;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("releaseguard.ai")
public record LlmSettings(@DefaultValue("fake") String provider, @DefaultValue("45") int timeoutSeconds,
                          @DefaultValue("16000") int maxOutputTokens, @DefaultValue("60000") int maxInputSize,
                          @DefaultValue("10") int userHourlyLimit, @DefaultValue("50") int workspaceDailyLimit,
                          @DefaultValue("1") int maxRetries, @DefaultValue("1") int maxRepairs, @DefaultValue("12") int maxTests,
                          @DefaultValue("6000") int investigationMaxOutputTokens, @DefaultValue OpenAi openai) {

    public record OpenAi(@DefaultValue("") String apiKey, @DefaultValue("") String model,
                         @DefaultValue("none") String reasoningEffort,
                         @DefaultValue("https://api.openai.com/v1") String baseUrl, BigDecimal inputPrice,
                         BigDecimal outputPrice) {

        @Override
        public String toString() {
            return "OpenAi[model=" + model + "]";
        }
    }

    public LlmSettings {
        between("LLM_TIMEOUT_SECONDS", timeoutSeconds, 5, 120);
        between("LLM_MAX_OUTPUT_TOKENS", maxOutputTokens, 500, 128_000);
        between("LLM_MAX_INPUT_SIZE", maxInputSize, 5_000, 400_000);
        between("LLM_USER_HOURLY_LIMIT", userHourlyLimit, 1, 1_000);
        between("LLM_WORKSPACE_DAILY_LIMIT", workspaceDailyLimit, 1, 10_000);
        between("LLM_MAX_RETRIES", maxRetries, 0, 1);
        between("LLM_MAX_REPAIRS", maxRepairs, 0, 1);
        between("LLM_MAX_TESTS", maxTests, 1, 12);
        between("LLM_INVESTIGATION_MAX_OUTPUT_TOKENS", investigationMaxOutputTokens, 500, 128_000);
    }

    private static void between(String name, int value, int min, int max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(name + " must be from " + min + " to " + max + ".");
        }
    }

    public int[] range(int least, int most) {
        return most <= maxTests ? new int[] {least, most} : new int[] {least <= maxTests ? least : 1, maxTests};
    }

    public Duration timeout() {
        return Duration.ofSeconds(timeoutSeconds);
    }

    public BigDecimal cost(Integer inputTokens, Integer outputTokens) {
        if (openai.inputPrice() == null || openai.outputPrice() == null || inputTokens == null || outputTokens == null) {
            return null;
        }
        return openai.inputPrice().multiply(BigDecimal.valueOf(inputTokens))
                .add(openai.outputPrice().multiply(BigDecimal.valueOf(outputTokens))).movePointLeft(6).setScale(6, RoundingMode.HALF_UP);
    }
}
