package com.releaseguard.core.run;

import com.releaseguard.core.common.ApiException;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.context.SmartLifecycle;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Component
class RunFeed implements SmartLifecycle {

    private static final long LIFE_MS = 60_000;
    private static final int MOST = 200;
    private final Map<UUID, List<SseEmitter>> open = new ConcurrentHashMap<>();

    private volatile boolean running;

    SseEmitter open(UUID run, String status, boolean ended) {
        if (open.values().stream().mapToInt(List::size).sum() >= MOST) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TOO_MANY_STREAMS", "Live updates are busy. The page refreshes by itself instead.");
        }
        SseEmitter emitter = new SseEmitter(LIFE_MS);
        if (!ended) {
            open.computeIfAbsent(run, id -> new CopyOnWriteArrayList<>()).add(emitter);
        }
        java.lang.Runnable forget = () -> open.computeIfPresent(run, (id, list) -> {
            list.remove(emitter);
            return list.isEmpty() ? null : list;
        });
        emitter.onCompletion(forget);
        emitter.onTimeout(emitter::complete);
        emitter.onError(e -> forget.run());
        send(emitter, run, status, ended);
        return emitter;
    }

    void changed(UUID run, String status, boolean ended) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                open.getOrDefault(run, List.of()).forEach(emitter -> send(emitter, run, status, ended));
            }
        });
    }

    @Override
    public void start() {
        running = true;
    }

    @Override
    public void stop() {
        running = false;
        open.values().forEach(list -> list.forEach(SseEmitter::complete));
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private static void send(SseEmitter emitter, UUID run, String status, boolean ended) {
        try {
            emitter.send(SseEmitter.event().name("run").reconnectTime(1_000).data(Map.of("runId", run.toString(), "status", status)));
            if (ended) {
                emitter.complete();
            }
        } catch (IOException | IllegalStateException e) {
            emitter.completeWithError(e);
        }
    }
}
