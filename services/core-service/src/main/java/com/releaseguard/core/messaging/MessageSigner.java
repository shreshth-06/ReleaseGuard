package com.releaseguard.core.messaging;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class MessageSigner {

    private static final Logger log = LoggerFactory.getLogger(MessageSigner.class);
    static final String KEY_ID = "core-1";
    private final PrivateKey key;

    MessageSigner(@Value("${releaseguard.signing-key-file}") String file) {
        try {
            if (file.isBlank()) {
                log.warn("No signing key is configured. The Browser Worker will refuse every task and test run.");
                key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPrivate();
            } else {
                String pem = Files.readString(Path.of(file)).replaceAll("-----[A-Z ]+-----|\\s", "");
                key = KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("The signing key cannot be read", e);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("The signing key file does not hold an Ed25519 private key");
        }
    }

    Map<String, Object> sign(Map<String, Object> event) {
        try {
            Signature signature = Signature.getInstance("Ed25519");
            signature.initSign(key);
            signature.update(Canonical.signedPart(new String(Canonical.bytes(event), java.nio.charset.StandardCharsets.UTF_8)));
            Map<String, Object> payload = copy((Map<?, ?>) event.get("payload"));
            payload.put("signature", Map.of("alg", "Ed25519", "keyId", KEY_ID, "value", Base64.getEncoder().encodeToString(signature.sign())));
            Map<String, Object> signed = new LinkedHashMap<>(event);
            signed.put("payload", payload);
            return signed;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Signing failed", e);
        }
    }

    private static Map<String, Object> copy(Map<?, ?> map) {
        Map<String, Object> copy = new LinkedHashMap<>();
        map.forEach((k, v) -> copy.put((String) k, v));
        return copy;
    }
}
