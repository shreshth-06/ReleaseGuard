package com.releaseguard.core.testcase;

import java.util.UUID;

public record Step(String action, UUID snapshotId, String elementRef, String unresolved, String relativePath,
                   String valueRef, String literal, String option, String expectedText, String matchMode,
                   String expectedPath, String expectedValue, String expectedValueRef, Integer expectedCount,
                   String label, String criterionId, Integer timeoutSeconds) {
}
