package com.releaseguard.core.environment;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface EnvironmentVersionRepository extends JpaRepository<EnvironmentVersion, UUID> {
}
