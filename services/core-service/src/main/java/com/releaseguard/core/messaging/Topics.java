package com.releaseguard.core.messaging;

import java.util.List;

public final class Topics {

    public static final String EXECUTION_RUN_REQUESTED = "rg.execution.run.requested.v1";
    public static final String EXECUTION_RUN_PROGRESSED = "rg.execution.run.progressed.v1";
    public static final String EXECUTION_RUN_COMPLETED = "rg.execution.run.completed.v1";
    public static final String EXECUTION_TEST_COMPLETED = "rg.execution.test.completed.v1";
    public static final String EXECUTION_CANCELLATION_REQUESTED = "rg.execution.cancellation.requested.v1";
    public static final String FAILURE_CLASSIFICATION_REQUESTED = "rg.failure.classification.requested.v1";
    public static final String FAILURE_CLASSIFICATION_COMPLETED = "rg.failure.classification.completed.v1";
    public static final String WORKER_TASK_REQUESTED = "rg.worker.task.requested.v1";
    public static final String WORKER_TASK_COMPLETED = "rg.worker.task.completed.v1";
    public static final String DIAGNOSTIC_PING_REQUESTED = "rg.diagnostic.ping.requested.v1";
    public static final String DIAGNOSTIC_PING_COMPLETED = "rg.diagnostic.ping.completed.v1";

    public static final List<String> ALL = List.of(
            EXECUTION_RUN_REQUESTED,
            EXECUTION_RUN_PROGRESSED,
            EXECUTION_RUN_COMPLETED,
            EXECUTION_TEST_COMPLETED,
            EXECUTION_CANCELLATION_REQUESTED,
            FAILURE_CLASSIFICATION_REQUESTED,
            FAILURE_CLASSIFICATION_COMPLETED,
            WORKER_TASK_REQUESTED,
            WORKER_TASK_COMPLETED,
            DIAGNOSTIC_PING_REQUESTED,
            DIAGNOSTIC_PING_COMPLETED);

    private Topics() {
    }

    public static String dlqFor(String topic) {
        if (!topic.startsWith("rg.") || topic.startsWith("rg.dlq.")) {
            throw new IllegalArgumentException("Not a ReleaseGuard source topic: " + topic);
        }
        return "rg.dlq." + topic.substring("rg.".length());
    }

    public static String eventTypeFor(String topic) {
        String[] parts = topic.split("\\.");
        return String.join("_", parts[1], parts[2], parts[3]).replace('-', '_').toUpperCase(java.util.Locale.ROOT);
    }
}
