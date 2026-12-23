package com.releaseguard.core.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(LlmSettings.class)
class LlmConfig {

    private static final Logger log = LoggerFactory.getLogger(LlmConfig.class);

    @Bean
    LlmGateway llmGateway(LlmSettings settings) {
        LlmGateway gateway = choose(settings);
        log.info("AI provider: {}, model: {}{}", gateway.provider(), gateway.model(),
                gateway.simulated() ? ". Answers are simulated. No AI is called" : "");
        return gateway;
    }

    static LlmGateway choose(LlmSettings settings) {
        return switch (settings.provider()) {
            case "fake" -> new FakeGateway();
            case "openai" -> {
                var openai = settings.openai();
                if (openai.apiKey().isBlank()) {
                    throw new IllegalStateException("LLM_PROVIDER is openai, but OPENAI_API_KEY is not set. "
                            + "Set the key, or set LLM_PROVIDER=fake. See README.md.");
                }
                if (openai.model().isBlank()) {
                    throw new IllegalStateException("LLM_PROVIDER is openai, but OPENAI_MODEL is not set.");
                }
                yield new OpenAiGateway(settings);
            }
            default -> throw new IllegalStateException("LLM_PROVIDER must be fake or openai.");
        };
    }
}
