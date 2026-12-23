package com.releaseguard.core.workspace;

import com.releaseguard.core.auth.Role;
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
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "workspace_memberships")
class Membership {

    enum Status {
        ACTIVE, REVOKED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    UUID id;
    UUID workspaceId;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id")
    User user;
    @Enumerated(EnumType.STRING)
    Role role;
    @Enumerated(EnumType.STRING)
    Status status = Status.ACTIVE;
    Instant createdAt = Instant.now();
    Instant updatedAt = Instant.now();

    Map<String, Object> auditView() {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("member", user.displayName);
        view.put("role", role);
        view.put("status", status);
        return view;
    }
}
