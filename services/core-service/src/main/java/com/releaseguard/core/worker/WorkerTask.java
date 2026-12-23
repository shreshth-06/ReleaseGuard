package com.releaseguard.core.worker;

import java.time.Instant;
import java.util.UUID;

public record WorkerTask(UUID id, String type, String status, String diagnosticCode, String buildLabel,
                         int environmentVersion, Instant createdAt, Instant completedAt) {
}
