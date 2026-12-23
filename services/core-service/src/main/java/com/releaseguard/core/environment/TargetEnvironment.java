package com.releaseguard.core.environment;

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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "environments")
class TargetEnvironment {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "project_id")
    Project project;
    @Enumerated(EnumType.STRING)
    EnvironmentName name;
    String baseUrl;
    @JdbcTypeCode(SqlTypes.JSON)
    List<String> allowedRoutePrefixes;
    String healthCheckPath;
    String browser = "CHROMIUM";
    @Enumerated(EnumType.STRING)
    EnvironmentStatus status = EnvironmentStatus.ACTIVE;
    @JdbcTypeCode(SqlTypes.JSON)
    Map<String, String> credentialSecretRefs;
    int configurationVersion = 1;
    Instant createdAt = Instant.now();
    Instant updatedAt = Instant.now();
    @Version
    Long version;

    Map<String, Object> auditView() {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("name", name);
        view.put("baseUrl", baseUrl);
        view.put("allowedRoutePrefixes", allowedRoutePrefixes);
        view.put("healthCheckPath", healthCheckPath);
        view.put("credentialRefs", credentialSecretRefs);
        view.put("status", status);
        view.put("configurationVersion", configurationVersion);
        return view;
    }
}
