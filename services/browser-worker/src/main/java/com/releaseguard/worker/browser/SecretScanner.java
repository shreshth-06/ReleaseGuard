package com.releaseguard.worker.browser;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public final class SecretScanner {

    public record Verdict(String code) {
        public boolean clean() {
            return code == null;
        }

        String scanStatus() {
            return code == null ? "PASSED" : code.equals("SECRET_FOUND") ? "SECRET_FOUND" : "SCAN_ERROR";
        }
    }

    private static final int MOST_ENTRIES = 5_000;
    private static final long MOST_UNPACKED = 150L * 1024 * 1024;
    private static final List<Pattern> SHAPES = List.of(
            Pattern.compile("\\b(proxy-)?authorization\\\\?\"?\\s*[:=]"), Pattern.compile("\"name\\\\?\"\\s*:\\s*\\\\?\"(authorization|proxy-authorization|cookie|set-cookie)\\\\?\""),
            Pattern.compile("\\b(set-)?cookie\\\\?\"?\\s*[:=]"), Pattern.compile("\\bbearer\\s+[a-z0-9._~+/-]{16,}"), Pattern.compile("\\bbasic\\s+[a-z0-9+/]{12,}={0,2}"),
            Pattern.compile("\\beyj[a-z0-9_-]{8,}\\.[a-z0-9_-]{8,}\\."), Pattern.compile("\\bsk-[a-z0-9_-]{20,}"), Pattern.compile("\\bakia[0-9a-z]{16}\\b"),
            Pattern.compile("-----begin [a-z ]*private key-----"), Pattern.compile("\\b(access|refresh|session|auth|csrf|api)[_-]?(token|key|id|secret)\\\\?\"?\\s*[:=]\\s*\\\\?\"?[a-z0-9._~+/-]{16,}"));

    private final Set<String> needles = new LinkedHashSet<>();

    public SecretScanner(Collection<String> secrets) {
        for (String secret : secrets) {
            for (String form : forms(secret)) {
                needles.add(latin(form).toLowerCase(Locale.ROOT));
            }
        }
    }

    private static String latin(String text) {
        return new String(text.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
    }

    static Set<String> forms(String secret) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        String url = URLEncoder.encode(secret, StandardCharsets.UTF_8);
        String html = secret.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
        String json = secret.replace("\\", "\\\\").replace("\"", "\\\"");
        Set<String> forms = new LinkedHashSet<>(List.of(secret, url, url.replace("+", "%20"), html, html.replace("'", "&#39;"), html.replace("'", "&#x27;"), json, json.replace("/", "\\/"),
                json.replace("\\", "\\\\").replace("\"", "\\\""), HexFormat.of().formatHex(bytes)));
        // Shreshth :: In a longer Base64 text the same bytes look different at each of three positions.
        for (int shift = 0; shift < 3; shift++) {
            byte[] shifted = new byte[shift + bytes.length];
            System.arraycopy(bytes, 0, shifted, shift, bytes.length);
            String text = Base64.getEncoder().withoutPadding().encodeToString(shifted);
            int from = shift == 0 ? 0 : shift + 1;
            int to = shifted.length / 3 * 4;
            if (to - from >= 8) {
                forms.add(text.substring(from, to));
                forms.add(text.substring(from, to).replace('+', '-').replace('/', '_'));
            }
        }
        return forms;
    }

    public Verdict scan(byte[] content, boolean zip, long maxBytes, long seconds) {
        if (content.length > maxBytes) {
            return new Verdict("TOO_LARGE");
        }
        var thread = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "secret-scan");
            t.setDaemon(true);
            return t;
        });
        try {
            return thread.submit(() -> zip ? archive(content) : new Verdict(found(content) ? "SECRET_FOUND" : null)).get(seconds, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            return new Verdict("SCAN_TIMEOUT");
        } catch (ExecutionException e) {
            return new Verdict(e.getCause() instanceof IOException || e.getCause() instanceof IllegalArgumentException ? "UNREADABLE" : "SCAN_ERROR");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Verdict("SCAN_ERROR");
        } finally {
            thread.shutdownNow();
        }
    }

    private Verdict archive(byte[] content) throws IOException {
        // Shreshth :: Java reads a damaged ZIP partly without an error, so entries are counted against its directory.
        int listed = 0;
        for (int i = 0; i + 4 <= content.length; i++) {
            if (content[i] == 'P' && content[i + 1] == 'K' && content[i + 2] == 5 && content[i + 3] == 6 && i + 12 <= content.length) {
                listed = (content[i + 10] & 0xff) | (content[i + 11] & 0xff) << 8;
            }
        }
        int entries = 0;
        long size = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(content))) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (++entries > MOST_ENTRIES) {
                    return new Verdict("TOO_LARGE");
                }
                ByteArrayOutputStream text = new ByteArrayOutputStream();
                byte[] part = new byte[64 * 1024];
                for (int n = zip.read(part); n >= 0; n = zip.read(part)) {
                    size += n;
                    if (size > MOST_UNPACKED) {
                        return new Verdict("TOO_LARGE");
                    }
                    text.write(part, 0, n);
                }
                byte[] bytes = text.toByteArray();
                if (bytes.length > 3 && bytes[0] == 'P' && bytes[1] == 'K') {
                    return new Verdict("UNREADABLE");
                }
                if (found(entry.getName().getBytes(StandardCharsets.UTF_8)) || found(bytes)) {
                    return new Verdict("SECRET_FOUND");
                }
            }
        }
        return new Verdict(entries == 0 || entries != listed ? "UNREADABLE" : null);
    }

    boolean found(byte[] content) {
        String text = new String(content, StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
        return needles.stream().anyMatch(text::contains) || SHAPES.stream().anyMatch(shape -> shape.matcher(text).find());
    }
}
