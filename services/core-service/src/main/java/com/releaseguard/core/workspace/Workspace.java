package com.releaseguard.core.workspace;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "workspaces")
class Workspace {

    @Id
    UUID id;
    String name;
    String slug;
    String timezone;
    int runTimeoutMinutes;
    int stepTimeoutSeconds;
    Instant createdAt;
    Instant updatedAt;
    @Version
    Long version;

    Map<String, Object> auditView() {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("name", name);
        view.put("timezone", timezone);
        view.put("runTimeoutMinutes", runTimeoutMinutes);
        view.put("stepTimeoutSeconds", stepTimeoutSeconds);
        return view;
    }
}
