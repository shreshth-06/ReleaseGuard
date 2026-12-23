package com.releaseguard.worker.browser;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class SecretScannerTest {

    private static final String SECRET = "S3cr&t/\"Pa<ss>'wörd+12";
    private static final SecretScanner SCANNER = new SecretScanner(List.of(SECRET, "qa.shopper@shop.example"));

    static List<String> written() {
        Base64.Encoder base64 = Base64.getEncoder();
        return List.of(SECRET, SECRET.toUpperCase(java.util.Locale.ROOT).replace("Ö", "ö"), URLEncoder.encode(SECRET, StandardCharsets.UTF_8), SECRET.replace("\"", "\\\""),
                "S3cr&amp;t/&quot;Pa&lt;ss&gt;'wörd+12", base64.encodeToString(SECRET.getBytes(StandardCharsets.UTF_8)),
                base64.encodeToString(("a:" + SECRET + "!").getBytes(StandardCharsets.UTF_8)), base64.encodeToString(("ab:" + SECRET).getBytes(StandardCharsets.UTF_8)),
                Base64.getUrlEncoder().encodeToString(("xyz" + SECRET).getBytes(StandardCharsets.UTF_8)), "QA.Shopper%40shop.example", "qa.shopper@shop.example");
    }

    private static SecretScanner.Verdict text(String content) {
        return SCANNER.scan(content.getBytes(StandardCharsets.UTF_8), false, 1_000_000, 5);
    }

    private static byte[] zip(String name, byte[] content) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("first.txt"));
            zip.write("harmless".getBytes(StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry(name));
            zip.write(content);
        }
        return bytes.toByteArray();
    }

    @ParameterizedTest
    @MethodSource("written")
    void knownValuesAreFoundAndRemovedHoweverTheyAreWritten(String form) throws Exception {
        String around = "before " + form + " after";
        assertThat(text(around).code()).isEqualTo("SECRET_FOUND");
        assertThat(SCANNER.scan(zip("trace.trace", around.getBytes(StandardCharsets.UTF_8)), true, 1_000_000, 5).code()).isEqualTo("SECRET_FOUND");
        var secrets = new Secrets(Map.of("A", "env:RG_A", "B", "env:RG_B"), n -> n.equals("RG_A") ? SECRET : "qa.shopper@shop.example");
        assertThat(text(secrets.redact(around)).clean()).as(secrets.redact(around)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Authorization: Basic dXNlcjpwYXNzd29yZA==", "{\"authorization\":\"x\"}", "{\"name\":\"Cookie\",\"value\":\"a=b\"}", "{\\\"name\\\":\\\"set-cookie\\\"}", "Set-Cookie: a=b", "cookie=abc",
            "Bearer abcdefghijklmnopqrst", "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.abc", "sk-abcdefghijklmnopqrstuvwx", "AKIAABCDEFGHIJKLMNOP", "-----BEGIN PRIVATE KEY-----", "access_token=abcdefghijklmnop1234",
            "\"sessionId\":\"0123456789abcdef0123\""})
    void thingsShapedLikeCredentialsAreFound(String content) {
        assertThat(text("x " + content).code()).isEqualTo("SECRET_FOUND");
    }

    @Test
    void ordinaryTextPasses() throws Exception {
        assertThat(text("GET /api/session 200. Your password is too short. Basic shirt. Token expired. Cookies are tasty.").clean()).isTrue();
        assertThat(SCANNER.scan(zip("a.txt", "fine".getBytes(StandardCharsets.UTF_8)), true, 1_000_000, 5).clean()).isTrue();
    }

    @Test
    void whateverCannotBeReadCompletelyIsUnsafe() throws Exception {
        byte[] good = zip("a.txt", "fine".getBytes(StandardCharsets.UTF_8));
        assertThat(SCANNER.scan(new byte[11], false, 10, 5).code()).isEqualTo("TOO_LARGE");
        assertThat(SCANNER.scan("no zip".getBytes(StandardCharsets.UTF_8), true, 1_000, 5).code()).isEqualTo("UNREADABLE");
        assertThat(SCANNER.scan(new byte[0], true, 1_000, 5).code()).isEqualTo("UNREADABLE");
        assertThat(SCANNER.scan(java.util.Arrays.copyOf(good, good.length / 2), true, 1_000, 5).clean()).isFalse();
        assertThat(SCANNER.scan(zip("inner.zip", good), true, 10_000, 5).code()).isEqualTo("UNREADABLE");
        assertThat(SCANNER.scan(zip("qa.shopper@shop.example.txt", new byte[1]), true, 10_000, 5).code()).isEqualTo("SECRET_FOUND");
        assertThat(SCANNER.scan(zip("bomb", new byte[160 * 1024 * 1024]), true, 10_000_000, 20).code()).isEqualTo("TOO_LARGE");
        assertThat(SCANNER.scan("slow ".repeat(4_000_000).getBytes(StandardCharsets.UTF_8), false, Long.MAX_VALUE, 0).code()).isEqualTo("SCAN_TIMEOUT");
        byte[] lost = good.clone();
        for (int i = 4; i + 4 < lost.length; i++) {
            if (lost[i] == 'P' && lost[i + 1] == 'K' && lost[i + 2] == 3 && lost[i + 3] == 4) {
                lost[i] = 0;
            }
        }
        assertThat(SCANNER.scan(lost, true, 10_000, 5).clean()).isFalse();
    }
}
