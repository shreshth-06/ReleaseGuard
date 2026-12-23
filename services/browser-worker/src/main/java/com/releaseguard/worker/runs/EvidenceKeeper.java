package com.releaseguard.worker.runs;

import com.releaseguard.worker.browser.CaseRunner.Captured;
import com.releaseguard.worker.browser.SecretScanner;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class EvidenceKeeper {

    private static final int MOST_FILES = 100;
    private static final long MB = 1024 * 1024;
    private static final Map<String, Long> LARGEST = Map.of("SCREENSHOT", 10 * MB, "TRACE_ZIP", 25 * MB, "CONSOLE_LOG", 2 * MB, "NETWORK_SUMMARY", 2 * MB);
    private static final Map<String, String> ENDINGS = Map.of("SCREENSHOT", ".png", "TRACE_ZIP", ".zip", "CONSOLE_LOG", ".txt", "NETWORK_SUMMARY", ".json");
    private final EvidenceStore store;

    public EvidenceKeeper(EvidenceStore store) {
        this.store = store;
    }

    List<Map<String, Object>> keep(String folder, List<Captured> captured, SecretScanner scanner) {
        List<Map<String, Object>> files = new ArrayList<>();
        for (Captured c : captured.subList(0, Math.min(MOST_FILES, captured.size()))) {
            // Shreshth :: A random name: the storage key could otherwise replace a file whose name can be guessed.
            UUID id = UUID.randomUUID();
            Map<String, Object> file = new LinkedHashMap<>(Map.of("artifactId", id.toString(), "type", c.type()));
            if (c.stepKey() != null) {
                file.put("stepKey", c.stepKey());
            }
            files.add(file);
            if (c.content() == null) {
                outcome(file, "NOT_CAPTURED", "NOT_SCANNED", c.reason());
                continue;
            }
            var verdict = scanner.scan(c.content(), c.type().equals("TRACE_ZIP"), LARGEST.get(c.type()), 20);
            if (!verdict.clean()) {
                outcome(file, "DISCARDED", verdict.code().equals("SECRET_FOUND") ? "SECRET_FOUND" : "SCAN_ERROR", verdict.code());
                continue;
            }
            String key = folder + "/" + id + ENDINGS.get(c.type());
            String sha256 = EvidenceStore.sha256(c.content());
            if (!store.put(key, c.contentType(), c.content(), sha256)) {
                outcome(file, "UPLOAD_FAILED", "PASSED", "STORAGE_UNAVAILABLE");
                continue;
            }
            file.putAll(Map.of("state", "STORED", "scanStatus", "PASSED", "objectKey", key, "contentType", c.contentType(), "sizeBytes", c.content().length, "sha256", "sha256:" + sha256));
        }
        return files;
    }

    private static void outcome(Map<String, Object> file, String state, String scan, String reason) {
        file.putAll(Map.of("state", state, "scanStatus", scan, "reasonCode", reason));
    }
}
