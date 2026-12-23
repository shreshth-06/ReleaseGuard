package com.releaseguard.core.environment;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Immutable
@Table(name = "environment_versions")
class EnvironmentVersion {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    UUID id;
    UUID environmentId;
    int configurationVersion;
    String baseUrl;
    @JdbcTypeCode(SqlTypes.JSON)
    List<String> allowedRoutePrefixes;
    String healthCheckPath;
    @JdbcTypeCode(SqlTypes.JSON)
    Map<String, String> credentialSecretRefs;
    UUID createdBy;
    Instant createdAt = Instant.now();

    protected EnvironmentVersion() {
    }

    EnvironmentVersion(TargetEnvironment e, UUID author) {
        environmentId = e.id;
        configurationVersion = e.configurationVersion;
        baseUrl = e.baseUrl;
        allowedRoutePrefixes = e.allowedRoutePrefixes;
        healthCheckPath = e.healthCheckPath;
        credentialSecretRefs = e.credentialSecretRefs;
        createdBy = author;
    }
}
