package com.releaseguard.core.aicall;

import org.springframework.mock.env.MockEnvironment;

public final class LeakGuards {

    private LeakGuards() {
    }

    public static LeakGuard with(String setting, String value) {
        return new LeakGuard(new MockEnvironment().withProperty(setting, value));
    }
}
