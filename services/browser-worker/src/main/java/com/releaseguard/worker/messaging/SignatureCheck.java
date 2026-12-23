package com.releaseguard.worker.messaging;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

@Component
public class SignatureCheck {

    private static final JsonMapper JSON = JsonMapper.builder().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();
    private static final String KEY_ID = "core-1";
    private final PublicKey key;

    SignatureCheck(@Value("${releaseguard.signing-public-key-file}") String file) {
        try {
            String pem = Files.readString(Path.of(file)).replaceAll("-----[A-Z ]+-----|\\s", "");
            key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(pem)));
        } catch (IOException e) {
            throw new UncheckedIOException("The public signing key cannot be read", e);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("The public signing key file does not hold an Ed25519 key", e);
        }
    }

    static byte[] canonical(Object value) {
        return JSON.writeValueAsString(value).getBytes(StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    static byte[] signedPart(JsonNode event) {
        Map<String, Object> map = JSON.treeToValue(event, Map.class);
        ((Map<String, Object>) map.get("payload")).remove("signature");
        return canonical(map);
    }

    public void require(JsonNode event) {
        JsonNode signature = event.at("/payload/signature");
        boolean good = false;
        try {
            if (signature.path("keyId").asString("").equals(KEY_ID)) {
                Signature check = Signature.getInstance("Ed25519");
                check.initVerify(key);
                check.update(signedPart(event));
                good = check.verify(Base64.getDecoder().decode(signature.path("value").asString("")));
            }
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            good = false;
        }
        if (!good) {
            throw new ContractViolationException("SIGNATURE_INVALID", "The signature of this message is not valid");
        }
    }

    public static String hash(JsonNode plan) {
        try {
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical(JSON.treeToValue(plan, Map.class))));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
