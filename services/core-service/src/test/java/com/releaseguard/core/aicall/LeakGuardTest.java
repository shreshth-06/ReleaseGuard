package com.releaseguard.core.aicall;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

class LeakGuardTest {

    private final LeakGuard guard = new LeakGuard(new MockEnvironment().withProperty("spring.datasource.password", "p\"ss-of-the-database")
            .withProperty("releaseguard.admin.password", "synthetic-admin-password"));

    @Test
    void ordinaryTextPasses() {
        assertThat(guard.refuse("{\"text\":\"The password box and the healthy-food page, version 1.0.0. Reset your password: click here.\"}", "/health", "1.0.0")).isEmpty();
        assertThat(guard.refuse("{\"page\":\"/healthy\"}", "/health", "1.0.0+none")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.0.0+BUG-03,BUG-07", "see BUG-07 here"})
    void theBuildLabelAndItsPartsStopThePrompt(String text) {
        assertThat(guard.refuse(text, "/health", "1.0.0+BUG-03,BUG-07")).contains("PROMPT_HAS_BUILD_LABEL");
    }

    @Test
    void theHealthPathStopsThePrompt() {
        assertThat(guard.refuse("{\"guidance\":\"look at /health first\"}", "/health", null)).contains("PROMPT_HAS_HEALTH_PATH");
        assertThat(guard.refuse("{\"guidance\":\"look at /HEALTH.\"}", "/health", null)).contains("PROMPT_HAS_HEALTH_PATH");
    }

    @ParameterizedTest
    @ValueSource(strings = {"synthetic-admin-password", "p\\\"ss-of-the-database", "sk-proj-abcdefghijklmnopqrstuvwx", "Authorization: Bearer abcdefghijklmnop1234",
            "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0In0.x", "-----BEGIN PRIVATE KEY", "QA_PASSWORD=hunter2hunter2", "Cookie: SESSION=abc"})
    void secretsStopThePrompt(String text) {
        assertThat(guard.refuse("{\"text\":\"" + text + "\"}", "/health", null)).contains("PROMPT_HAS_SECRET");
    }
}
