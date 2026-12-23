package com.releaseguard.core.ai;

import com.openai.errors.OpenAIException;
import com.openai.errors.OpenAIIoException;
import com.openai.errors.OpenAIServiceException;
import com.releaseguard.core.ai.LlmFailure.Reason;
import java.io.InterruptedIOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.responses.OpenAiResponsesChatModel;
import org.springframework.ai.openai.responses.OpenAiResponsesChatOptions;
import org.springframework.ai.openai.responses.OpenAiResponsesException;
import org.springframework.ai.openai.responses.OpenAiResponsesMetadata;

final class OpenAiGateway implements LlmGateway {

    private static final Set<String> EFFORTS = Set.of("none", "low", "medium", "high", "xhigh", "max");

    private final OpenAiResponsesChatModel model;
    private final OpenAiResponsesChatOptions tests;
    private final OpenAiResponsesChatOptions investigation;
    private final ThreadLocal<String> requestId = new ThreadLocal<>();

    OpenAiGateway(LlmSettings all) {
        var settings = all.openai();
        requireSafe(settings.baseUrl());
        if (!EFFORTS.contains(settings.reasoningEffort())) {
            throw new IllegalStateException("OPENAI_REASONING_EFFORT must be one of none, low, medium, high, xhigh, max.");
        }
        tests = options(all, AnswerFormat.TESTS, all.maxOutputTokens());
        investigation = options(all, AnswerFormat.INVESTIGATION, all.investigationMaxOutputTokens());
        model = OpenAiResponsesChatModel.builder().options(tests).httpClientBuilderCustomizer(http -> http.interceptor(chain -> {
            var response = chain.proceed(chain.request());
            requestId.set(response.header("x-request-id"));
            return response;
        })).build();
    }

    private static OpenAiResponsesChatOptions options(LlmSettings all, String format, int maxOutputTokens) {
        var settings = all.openai();
        return OpenAiResponsesChatOptions.builder().baseUrl(settings.baseUrl()).apiKey(settings.apiKey()).model(settings.model())
                .reasoningEffort(settings.reasoningEffort()).outputSchema(AnswerFormat.forProvider(format)).maxOutputTokens(maxOutputTokens)
                .timeout(all.timeout()).maxRetries(0).build();
    }

    // Shreshth :: The key must never travel unencrypted, except to a test server on this machine.
    private static void requireSafe(String address) {
        URI uri = URI.create(address);
        if (!"https".equals(uri.getScheme()) && !Set.of("localhost", "127.0.0.1").contains(String.valueOf(uri.getHost()))) {
            throw new IllegalStateException("The OpenAI address must use https.");
        }
    }

    @Override
    public Answer generateTests(GenerationPromptInput input) throws LlmFailure {
        return ask(GenerationPromptAssembler.INSTRUCTIONS, GenerationPromptAssembler.render(input), tests);
    }

    @Override
    public Answer investigate(InvestigationPromptInput input) throws LlmFailure {
        return ask(InvestigationPromptAssembler.INSTRUCTIONS, InvestigationPromptAssembler.render(input), investigation);
    }

    private Answer ask(String instructions, String data, OpenAiResponsesChatOptions options) throws LlmFailure {
        requestId.remove();
        ChatResponse response;
        try {
            response = model.call(new Prompt(List.of(new SystemMessage(instructions), new UserMessage(data)), options));
        } catch (OpenAIServiceException e) {
            throw new LlmFailure(reason(e), retryAfter(e), requestId.get());
        } catch (OpenAIIoException e) {
            throw new LlmFailure(timedOut(e) ? Reason.TIMEOUT : Reason.UNREACHABLE, null, requestId.get());
        } catch (OpenAiResponsesException e) {
            throw new LlmFailure("rate_limit_exceeded".equals(e.getCode()) ? Reason.RATE_LIMITED : Reason.PROVIDER_ERROR, null, requestId.get());
        } catch (OpenAIException | IllegalStateException e) {
            throw new LlmFailure(Reason.UNREADABLE, null, requestId.get());
        }
        return read(response);
    }

    private Answer read(ChatResponse response) throws LlmFailure {
        var usage = response.getMetadata().getUsage();
        boolean counted = usage != null && usage.getTotalTokens() != null && usage.getTotalTokens() > 0;
        var result = response.getResult();
        String text = result == null ? null : result.getOutput().getText();
        Answer answer = new Answer(text, requestId.get() == null ? response.getMetadata().getId() : requestId.get(),
                counted ? usage.getPromptTokens() : null, counted ? usage.getCompletionTokens() : null);
        if (result != null) {
            var metadata = result.getMetadata();
            Object refusal = metadata.get(OpenAiResponsesMetadata.REFUSAL);
            if (refusal != null && !refusal.toString().isBlank() || "CONTENT_FILTER".equals(metadata.getFinishReason())) {
                throw new LlmFailure(Reason.REFUSED, null, answer);
            }
            if (!"STOP".equals(metadata.getFinishReason())) {
                throw new LlmFailure("LENGTH".equals(metadata.getFinishReason()) ? Reason.CUT_OFF : Reason.UNREADABLE, null, answer);
            }
        }
        return answer;
    }

    private static Reason reason(OpenAIServiceException e) {
        int status = e.statusCode();
        if (status == 429) {
            return e.code().filter("insufficient_quota"::equals).isPresent() ? Reason.QUOTA_EXCEEDED : Reason.RATE_LIMITED;
        }
        return status >= 500 || status == 408 ? Reason.PROVIDER_ERROR
                : status == 401 || status == 403 ? Reason.KEY_REFUSED : Reason.REQUEST_REFUSED;
    }

    private static Duration retryAfter(OpenAIServiceException e) {
        try {
            return e.headers().values("retry-after").stream().findFirst()
                    .map(v -> Duration.ofSeconds(Math.max(0, Long.parseLong(v.strip())))).orElse(null);
        } catch (NumberFormatException | ArithmeticException notSeconds) {
            return null;
        }
    }

    private static boolean timedOut(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof InterruptedIOException) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String provider() {
        return "openai";
    }

    @Override
    public String model() {
        return tests.getModel();
    }

    @Override
    public boolean simulated() {
        return false;
    }
}
