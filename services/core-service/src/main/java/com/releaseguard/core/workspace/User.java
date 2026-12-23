package com.releaseguard.core.workspace;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.DynamicUpdate;

@Entity
@DynamicUpdate
@Table(name = "users")
class User {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    UUID id;
    String email;
    String displayName;
    String passwordHash;
    int credentialVersion = 1;
    String status;
    Instant lastLoginAt;
    Instant createdAt = Instant.now();
    Instant updatedAt = Instant.now();
}
