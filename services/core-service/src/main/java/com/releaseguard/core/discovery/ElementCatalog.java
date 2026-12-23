package com.releaseguard.core.discovery;

import com.releaseguard.core.auth.CurrentUser;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class ElementCatalog {

    public record Snapshot(UUID id, UUID environmentId, boolean finished) {
    }

    private final Discoveries discoveries;
    private final JdbcClient jdbc;

    ElementCatalog(Discoveries discoveries, JdbcClient jdbc) {
        this.discoveries = discoveries;
        this.jdbc = jdbc;
    }

    public Optional<Snapshot> snapshot(CurrentUser user, UUID id) {
        return discoveries.find(user.workspaceId(), id).map(s -> new Snapshot(s.id(), s.environmentId(),
                s.status().equals("SUCCEEDED") || s.status().equals("PARTIAL")));
    }

    public List<DiscoveredElement> verified(UUID snapshot) {
        return discoveries.verified(snapshot).stream().map(ElementCatalog::view).toList();
    }

    public Optional<DiscoveredElement> element(UUID environment, UUID snapshot, String key) {
        return discoveries.element(environment, snapshot, key).map(ElementCatalog::view);
    }

    public Optional<String> buildLabel(UUID snapshot) {
        return jdbc.sql("SELECT t.build_label FROM worker_tasks t JOIN discovery_snapshots s ON s.task_id = t.id WHERE s.id = ? AND t.build_label IS NOT NULL")
                .param(snapshot).query(String.class).optional();
    }

    private static DiscoveredElement view(Discoveries.Element e) {
        return new DiscoveredElement(e.elementKey(), e.route(), e.stateKey(), e.role(), e.accessibleName(), e.text(), e.locator(),
                e.verification().equals("VERIFIED"));
    }
}
