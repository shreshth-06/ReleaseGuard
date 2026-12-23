package com.releaseguard.core.audit;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Immutable
@Table(name = "audit_events")
class AuditEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    UUID id;
    UUID workspaceId;
    UUID projectId;
    UUID actorId;
    String entityType;
    UUID entityId;
    String action;
    @JdbcTypeCode(SqlTypes.JSON)
    Map<String, Object> beforeValue;
    @JdbcTypeCode(SqlTypes.JSON)
    Map<String, Object> afterValue;
    UUID correlationId;
    Instant createdAt;
}
