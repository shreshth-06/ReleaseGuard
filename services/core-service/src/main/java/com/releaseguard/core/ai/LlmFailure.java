package com.releaseguard.core.ai;

import java.time.Duration;

public class LlmFailure extends Exception {

    public enum Reason {
        RATE_LIMITED(true), PROVIDER_ERROR(true), TIMEOUT(true), UNREACHABLE(true),
        QUOTA_EXCEEDED(false), KEY_REFUSED(false), REQUEST_REFUSED(false), REFUSED(false), CUT_OFF(false), UNREADABLE(false);

        public final boolean passing;

        Reason(boolean passing) {
            this.passing = passing;
        }
    }

    private final Reason reason;
    private final Duration retryAfter;
    private final LlmGateway.Answer usage;

    public LlmFailure(Reason reason, Duration retryAfter, String requestId) {
        this(reason, retryAfter, new LlmGateway.Answer(null, requestId, null, null));
    }

    public LlmFailure(Reason reason, Duration retryAfter, LlmGateway.Answer usage) {
        super(reason.name(), null, false, false);
        this.reason = reason;
        this.retryAfter = retryAfter;
        this.usage = usage;
    }

    public Reason reason() {
        return reason;
    }

    public Duration retryAfter() {
        return retryAfter;
    }

    public LlmGateway.Answer usage() {
        return usage;
    }
}
