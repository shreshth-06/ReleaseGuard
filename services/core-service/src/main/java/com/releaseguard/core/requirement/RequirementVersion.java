package com.releaseguard.core.requirement;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "requirement_versions")
class RequirementVersion {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    UUID id;
    UUID requirementId;
    int versionNumber;
    String title;
    String description;
    @Enumerated(EnumType.STRING)
    Priority priority;
    @JdbcTypeCode(SqlTypes.JSON)
    List<String> tags;
    String sourceReference;
    String contentHash;
    UUID createdBy;
    Instant createdAt = Instant.now();
    @OneToMany(mappedBy = "requirementVersion", cascade = CascadeType.PERSIST)
    @OrderBy("sequenceNo")
    @BatchSize(size = 50)
    List<AcceptanceCriterion> criteria = new ArrayList<>();

    Map<String, Object> auditView(RequirementStatus status) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("revision", versionNumber);
        view.put("title", title);
        view.put("priority", priority);
        view.put("status", status);
        view.put("criteria", criteria.stream().map(c -> c.criterionKey).toList());
        view.put("contentHash", contentHash);
        return view;
    }
}
