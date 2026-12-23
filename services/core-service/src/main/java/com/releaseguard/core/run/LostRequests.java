package com.releaseguard.core.run;

import com.releaseguard.core.messaging.Topics;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class LostRequests implements DisposableBean {

    static final String WORKER_GROUP = "rg.browser-worker.execution";
    private static final int TIMEOUT_MS = 2_500;
    private static final Logger log = LoggerFactory.getLogger(LostRequests.class);

    private final Runs runs;
    private final RunTracker tracker;
    private final Map<String, Object> config;
    private final Duration grace;
    private final Map<UUID, Long> read = new HashMap<>();
    private Admin admin;

    LostRequests(Runs runs, RunTracker tracker, KafkaAdmin kafka, @Value("${releaseguard.lost-run-grace:PT60S}") Duration grace) {
        this.runs = runs;
        this.tracker = tracker;
        this.grace = grace;
        this.config = new HashMap<>(kafka.getConfigurationProperties());
        this.config.put("request.timeout.ms", TIMEOUT_MS);
        this.config.put("default.api.timeout.ms", TIMEOUT_MS);
    }

    @Scheduled(initialDelayString = "${releaseguard.lease-check-delay:PT75S}", fixedDelayString = "PT5S")
    void end() {
        tracker.endExpired();
        // Shreshth :: Read before Kafka is asked, so every request in this list is part of the answer.
        List<UUID> waiting = runs.queuedAndSent();
        read.keySet().retainAll(waiting);
        if (waiting.isEmpty()) {
            return;
        }
        boolean all;
        try {
            all = everythingWasRead();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        } catch (Exception e) {
            log.debug("The Worker's progress is unknown: {}", e.getClass().getSimpleName());
            read.clear();
            return;
        }
        long now = System.nanoTime();
        if (all) {
            waiting.forEach(id -> read.putIfAbsent(id, now));
        }
        read.entrySet().stream().filter(e -> now - e.getValue() >= grace.toNanos()).map(Map.Entry::getKey).toList().forEach(tracker::endLost);
    }

    private boolean everythingWasRead() throws Exception {
        var partitions = admin().describeTopics(List.of(Topics.EXECUTION_RUN_REQUESTED)).allTopicNames().get(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .get(Topics.EXECUTION_RUN_REQUESTED).partitions();
        Map<TopicPartition, OffsetSpec> latest = new HashMap<>();
        partitions.forEach(p -> latest.put(new TopicPartition(Topics.EXECUTION_RUN_REQUESTED, p.partition()), OffsetSpec.latest()));
        var ends = admin().listOffsets(latest).all().get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
        var positions = admin().listConsumerGroupOffsets(WORKER_GROUP).partitionsToOffsetAndMetadata().get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
        return ends.entrySet().stream().allMatch(end -> {
            var position = positions.get(end.getKey());
            return end.getValue().offset() == 0 || position != null && position.offset() >= end.getValue().offset();
        });
    }

    private Admin admin() {
        if (admin == null) {
            admin = Admin.create(config);
        }
        return admin;
    }

    @Override
    public void destroy() {
        if (admin != null) {
            admin.close(Duration.ofSeconds(2));
        }
    }
}
