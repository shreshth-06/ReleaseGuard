package com.releaseguard.worker.messaging;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

public final class CoreSigner {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final KeyPair KEYS = keys();

    private CoreSigner() {
    }

    static KeyPair keys() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String publicKeyFile() throws Exception {
        Path file = Files.createTempFile("core-public", ".pem");
        file.toFile().deleteOnExit();
        return Files.writeString(file, "-----BEGIN PUBLIC KEY-----\n" + Base64.getMimeEncoder().encodeToString(KEYS.getPublic().getEncoded()) + "\n-----END PUBLIC KEY-----\n").toString();
    }

    public static String sign(String event) {
        return sign(event, KEYS);
    }

    static String sign(String event, KeyPair keys) {
        try {
            JsonNode json = JSON.readTree(event);
            Signature signature = Signature.getInstance("Ed25519");
            signature.initSign(keys.getPrivate());
            signature.update(SignatureCheck.signedPart(json));
            ((ObjectNode) json.get("payload")).set("signature", JSON.valueToTree(Map.of("alg", "Ed25519", "keyId", "core-1", "value", Base64.getEncoder().encodeToString(signature.sign()))));
            return json.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
