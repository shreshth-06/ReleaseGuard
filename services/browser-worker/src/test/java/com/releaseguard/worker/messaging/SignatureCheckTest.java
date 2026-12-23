package com.releaseguard.worker.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class SignatureCheckTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final Path folder = Path.of(System.getProperty("contracts.dir"), "signing");

    @Test
    void theSignedPartIsSpelledAsAgreedWithCore() throws Exception {
        assertThat(new String(SignatureCheck.signedPart(JSON.readTree(Files.readString(folder.resolve("event.json")))), StandardCharsets.UTF_8))
                .isEqualTo(Files.readString(folder.resolve("event.canonical.json")));
    }

    @Test
    void onlyAnUnchangedMessageFromCoreIsAccepted() throws Exception {
        var check = new SignatureCheck(CoreSigner.publicKeyFile());
        String event = Files.readString(folder.resolve("event.json"));
        String signed = CoreSigner.sign(event);
        check.require(JSON.readTree(signed));

        ObjectNode turned = (ObjectNode) JSON.readTree(signed);
        turned.set("eventId", turned.remove("eventId"));
        check.require(turned);
        refused(check, event);
        refused(check, CoreSigner.sign(event, CoreSigner.keys()));
        refused(check, signed.replace("core-1", "core-2"));
        refused(check, signed.replace("\"value\":\"", "\"value\":\"AAAA"));
        for (String field : new String[] {"/payload", "/payload/environment", "/payload/testCases/0", "/payload/testCases/0/plan", "/payload/testCases/0/approval", ""}) {
            ObjectNode changed = (ObjectNode) JSON.readTree(signed);
            ((ObjectNode) changed.at(field)).put("extra", 1);
            refused(check, changed.toString());
        }
    }

    private static void refused(SignatureCheck check, String event) {
        assertThatThrownBy(() -> check.require(JSON.readTree(event))).isInstanceOfSatisfying(ContractViolationException.class, e -> assertThat(e.code()).isEqualTo("SIGNATURE_INVALID"));
    }
}
