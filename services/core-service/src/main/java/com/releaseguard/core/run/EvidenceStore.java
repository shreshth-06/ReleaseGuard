package com.releaseguard.core.run;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class EvidenceStore {

    static class Unavailable extends IOException {
        Unavailable(String message) {
            super(message);
        }
    }

    static class Missing extends Unavailable {
        Missing() {
            super("not in the store");
        }
    }

    private static final String EMPTY = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();
    private final URI endpoint;
    private final String bucket;
    private final String accessKey;
    private final String secretKey;

    EvidenceStore(@Value("${releaseguard.evidence.endpoint}") URI endpoint, @Value("${releaseguard.evidence.bucket}") String bucket,
                  @Value("${releaseguard.evidence.access-key}") String accessKey, @Value("${releaseguard.evidence.secret-key}") String secretKey) {
        this.endpoint = endpoint;
        this.bucket = bucket;
        this.accessKey = accessKey;
        this.secretKey = secretKey;
    }

    InputStream open(String key) throws Unavailable {
        if (!key.matches("[A-Za-z0-9./-]+")) {
            throw new Unavailable("unusual object key");
        }
        String path = "/" + bucket + "/" + key;
        String time = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC).format(Instant.now());
        String scope = time.substring(0, 8) + "/us-east-1/s3/aws4_request";
        String request = "GET\n" + path + "\n\nhost:" + endpoint.getAuthority() + "\nx-amz-content-sha256:" + EMPTY + "\nx-amz-date:" + time
                + "\n\nhost;x-amz-content-sha256;x-amz-date\n" + EMPTY;
        try {
            byte[] key4 = hmac(hmac(hmac(hmac(("AWS4" + secretKey).getBytes(StandardCharsets.UTF_8), time.substring(0, 8)), "us-east-1"), "s3"), "aws4_request");
            String signature = HexFormat.of().formatHex(hmac(key4, "AWS4-HMAC-SHA256\n" + time + "\n" + scope + "\n"
                    + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(request.getBytes(StandardCharsets.UTF_8)))));
            var response = http.send(HttpRequest.newBuilder(endpoint.resolve(path)).timeout(Duration.ofSeconds(20)).header("x-amz-date", time).header("x-amz-content-sha256", EMPTY)
                    .header("Authorization", "AWS4-HMAC-SHA256 Credential=" + accessKey + "/" + scope + ", SignedHeaders=host;x-amz-content-sha256;x-amz-date, Signature=" + signature)
                    .build(), HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() != 200) {
                response.body().close();
                if (response.statusCode() == 404) {
                    throw new Missing();
                }
                throw new Unavailable("storage answered " + response.statusCode());
            }
            return response.body();
        } catch (Unavailable e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Unavailable("interrupted");
        } catch (IOException | GeneralSecurityException e) {
            throw new Unavailable(e.getClass().getSimpleName());
        }
    }

    private static byte[] hmac(byte[] key, String text) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
    }
}
