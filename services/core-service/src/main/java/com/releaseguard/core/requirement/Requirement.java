package com.releaseguard.core.requirement;

import com.releaseguard.core.project.Project;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "requirements")
class Requirement {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "project_id")
    Project project;
    String displayKey;
    int currentVersion = 1;
    String title;
    String description;
    @Enumerated(EnumType.STRING)
    Priority priority;
    @Enumerated(EnumType.STRING)
    RequirementStatus status = RequirementStatus.DRAFT;
    int criteriaCount;
    int lastCriterionNumber;
    UUID createdBy;
    Instant createdAt = Instant.now();
    Instant updatedAt = Instant.now();
    Instant archivedAt;
    @Version
    Long version;
}
