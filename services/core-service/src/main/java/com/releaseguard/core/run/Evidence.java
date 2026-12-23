package com.releaseguard.core.run;

import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.common.ApiException;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
class Evidence {

    private static final Logger log = LoggerFactory.getLogger(Evidence.class);
    private final Runs runs;
    private final EvidenceStore store;

    Evidence(Runs runs, EvidenceStore store) {
        this.runs = runs;
        this.store = store;
    }

    Runs.Artifact find(CurrentUser user, UUID id) {
        return runs.artifact(user.workspaceId(), id).orElseThrow(ApiException::notFound);
    }

    void send(CurrentUser user, UUID id, HttpServletResponse response) throws IOException {
        var artifact = find(user, id);
        if (!artifact.state().equals("STORED")) {
            throw ApiException.conflict("ARTIFACT_NOT_STORED", "This file was not stored, so there is nothing to download.");
        }
        try (InputStream in = store.open(runs.objectKey(id))) {
            response.setContentType(artifact.contentType());
            response.setContentLengthLong(artifact.sizeBytes());
            response.setHeader("Content-Disposition", ContentDisposition.attachment().filename(artifact.fileName()).build().toString());
            // Shreshth :: It came from a tested application, so it must never run as a page of ours.
            response.setHeader("Content-Security-Policy", "default-src 'none'; sandbox");
            copy(in, response.getOutputStream(), artifact);
        } catch (EvidenceStore.Unavailable e) {
            if (!response.isCommitted()) {
                response.reset();
            }
            log.error("Evidence {} cannot be read: {}", id, e.getMessage());
            if (e instanceof EvidenceStore.Missing) {
                throw new ApiException(HttpStatus.GONE, "ARTIFACT_REMOVED", "This file is no longer in the evidence store. The test result is not affected.");
            }
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "ARTIFACT_UNAVAILABLE", "This file cannot be read at the moment. The test result is not affected.");
        }
    }

    String text(UUID workspace, UUID id) throws EvidenceStore.Unavailable {
        var artifact = runs.artifact(workspace, id).orElseThrow(ApiException::notFound);
        var text = new java.io.ByteArrayOutputStream();
        try (InputStream in = store.open(runs.objectKey(id))) {
            copy(in, text, artifact);
        } catch (EvidenceStore.Unavailable e) {
            throw e;
        } catch (IOException e) {
            throw new EvidenceStore.Unavailable(e.getClass().getSimpleName());
        }
        return text.toString(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static void copy(InputStream in, OutputStream out, Runs.Artifact artifact) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        long size = 0;
        byte[] held = in.readNBytes(64 * 1024);
        while (true) {
            digest.update(held);
            size += held.length;
            byte[] next = in.readNBytes(64 * 1024);
            if (next.length == 0) {
                break;
            }
            out.write(held);
            held = next;
        }
        if (size != artifact.sizeBytes() || !("sha256:" + HexFormat.of().formatHex(digest.digest())).equals(artifact.sha256())) {
            log.error("Evidence {} differs from what was stored", artifact.id());
            throw new EvidenceStore.Unavailable("content changed");
        }
        out.write(held);
        out.flush();
    }
}
