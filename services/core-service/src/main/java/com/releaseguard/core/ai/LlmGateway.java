package com.releaseguard.core.ai;

public interface LlmGateway {

    record Answer(String text, String requestId, Integer inputTokens, Integer outputTokens) {
    }

    Answer generateTests(GenerationPromptInput input) throws LlmFailure;

    Answer investigate(InvestigationPromptInput input) throws LlmFailure;

    String provider();

    String model();

    boolean simulated();
}
