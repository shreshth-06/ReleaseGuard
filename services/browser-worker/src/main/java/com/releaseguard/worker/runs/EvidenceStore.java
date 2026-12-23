package com.releaseguard.worker.runs;

import java.io.IOException;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class EvidenceStore {

    private static final Logger log = LoggerFactory.getLogger(EvidenceStore.class);
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(4)).build();
    private final URI endpoint;
    private final String bucket;
    private final String accessKey;
    private final String secretKey;

    public EvidenceStore(@Value("${releaseguard.evidence.endpoint}") URI endpoint, @Value("${releaseguard.evidence.bucket}") String bucket,
                         @Value("${releaseguard.evidence.access-key}") String accessKey, @Value("${releaseguard.evidence.secret-key}") String secretKey) {
        this.endpoint = endpoint;
        this.bucket = bucket;
        this.accessKey = accessKey;
        this.secretKey = secretKey;
    }

    public boolean put(String key, String contentType, byte[] content, String sha256) {
        return once(key, contentType, content, sha256) || once(key, contentType, content, sha256);
    }

    private boolean once(String key, String contentType, byte[] content, String sha256) {
        String path = "/" + bucket + "/" + key;
        String time = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC).format(Instant.now());
        String scope = time.substring(0, 8) + "/us-east-1/s3/aws4_request";
        String request = "PUT\n" + path + "\n\ncontent-type:" + contentType + "\nhost:" + endpoint.getAuthority() + "\nx-amz-content-sha256:" + sha256 + "\nx-amz-date:" + time
                + "\n\ncontent-type;host;x-amz-content-sha256;x-amz-date\n" + sha256;
        try {
            byte[] key4 = hmac(hmac(hmac(hmac(("AWS4" + secretKey).getBytes(StandardCharsets.UTF_8), time.substring(0, 8)), "us-east-1"), "s3"), "aws4_request");
            String signature = HexFormat.of().formatHex(hmac(key4, "AWS4-HMAC-SHA256\n" + time + "\n" + scope + "\n" + sha256(request.getBytes(StandardCharsets.UTF_8))));
            var response = http.send(HttpRequest.newBuilder(endpoint.resolve(path)).timeout(Duration.ofSeconds(15)).header("Content-Type", contentType).header("x-amz-date", time)
                    .header("x-amz-content-sha256", sha256).header("Authorization", "AWS4-HMAC-SHA256 Credential=" + accessKey + "/" + scope
                            + ", SignedHeaders=content-type;host;x-amz-content-sha256;x-amz-date, Signature=" + signature)
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(content)).build(), HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() != 200) {
                log.warn("The evidence store answered {}", response.statusCode());
            }
            return response.statusCode() == 200;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (IOException | GeneralSecurityException e) {
            log.warn("The evidence store cannot be reached: {}", e.getClass().getSimpleName());
            return false;
        }
    }

    static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] hmac(byte[] key, String text) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
    }
}
