package com.releaseguard.core.project;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.Formula;

@Entity
@Table(name = "projects")
public class Project {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    UUID id;
    UUID workspaceId;
    String projectKey;
    String name;
    String description;
    @Enumerated(EnumType.STRING)
    ProjectStatus status = ProjectStatus.ACTIVE;
    UUID ownerUserId;
    @Column(updatable = false)
    int lastRequirementNumber;
    @Formula("(select count(*) from requirements r where r.project_id = id and r.archived_at is null)")
    int requirementCount;
    @Formula("(select count(*) from test_cases t where t.project_id = id and t.status <> 'ARCHIVED')")
    int testCaseCount;
    Instant createdAt = Instant.now();
    Instant updatedAt = Instant.now();
    Instant archivedAt;
    @Version
    Long version;

    public UUID id() {
        return id;
    }

    public String name() {
        return name;
    }

    public String projectKey() {
        return projectKey;
    }

    public ProjectStatus status() {
        return status;
    }

    Map<String, Object> auditView(String owner) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("projectKey", projectKey);
        view.put("name", name);
        view.put("description", description);
        view.put("owner", owner);
        view.put("status", status);
        return view;
    }
}
