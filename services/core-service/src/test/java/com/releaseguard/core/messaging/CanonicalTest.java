package com.releaseguard.core.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class CanonicalTest {

    @Test
    void theSignedPartIsSpelledAsAgreed() throws Exception {
        Path folder = Path.of("../../contracts/signing");
        assertThat(new String(Canonical.signedPart(Files.readString(folder.resolve("event.json"))), StandardCharsets.UTF_8))
                .isEqualTo(Files.readString(folder.resolve("event.canonical.json")));
    }
}
