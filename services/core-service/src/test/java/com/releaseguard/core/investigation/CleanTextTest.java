package com.releaseguard.core.investigation;

import static com.releaseguard.core.investigation.EvidenceList.LEFT_OUT;
import static org.assertj.core.api.Assertions.assertThat;

import com.releaseguard.core.aicall.LeakGuard;
import com.releaseguard.core.aicall.LeakGuards;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class CleanTextTest {

    private final LeakGuard guard = LeakGuards.with("releaseguard.admin.password", "synthetic-admin-password");

    private String clean(String text) {
        return EvidenceList.clean(guard, text, 120, "/health", "1.0.0+BUG-08");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"GET http://buggyshop:3001/cart failed | GET /cart failed", "at https://shop.example.com/a/b.js:10 | at /a/b.js:10",
            "ws://10.0.0.7:9000/live closed | /live closed", "/login?token=abc123&next=/cart was refused | /login?[left out] was refused", "Is it there? Yes = no | Is it there? Yes = no",
            "Mail to jo.smith+x@mail.example.com failed | Mail to [email address] failed", "Card 4111 1111 1111 1111 was refused | Card [long number] was refused",
            "Took 1234567 ms, total $1,234.50 | Took 1234567 ms, total $1,234.50"})
    void addressesQueriesPeopleAndCardsAreRemoved(String text, String expected) {
        assertThat(clean(text)).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Authorization: Bearer abcdefghijklmnop1234", "the key is sk-proj-abcdefghijklmnopqrstuvwx", "Cookie: SESSION=abc", "password=hunter2hunter2", "typed synthetic-admin-password",
            "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0In0.x", "GET /health answered", "running 1.0.0+BUG-08", "BUG-08 is on"})
    void aTextThatMayHoldASecretOrTheAnswerIsLeftOutAsAWhole(String text) {
        assertThat(clean(text)).isEqualTo(LEFT_OUT);
    }

    @Test
    void longTextIsCutWithoutBreakingACharacterAndControlCharactersGo() {
        assertThat(clean("a\u0000b\nc\td")).isEqualTo("a b c d");
        assertThat(clean("x".repeat(500))).hasSize(120).endsWith("x…");
        String cut = clean("x".repeat(118) + "😀😀😀");
        assertThat(cut).endsWith("…").hasSizeLessThanOrEqualTo(120);
        assertThat(cut.chars().filter(c -> Character.isSurrogate((char) c)).count() % 2).isZero();
        assertThat(clean(null)).isEmpty();
    }
}
