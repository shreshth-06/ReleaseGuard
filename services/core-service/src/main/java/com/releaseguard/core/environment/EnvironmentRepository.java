package com.releaseguard.core.environment;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface EnvironmentRepository extends JpaRepository<TargetEnvironment, UUID> {

    @Query("select e from TargetEnvironment e join fetch e.project p where p.id in :projectIds order by e.name")
    List<TargetEnvironment> ofProjects(Collection<UUID> projectIds);

    @Query("select e from TargetEnvironment e join fetch e.project p where e.id = :id and p.workspaceId = :workspaceId")
    Optional<TargetEnvironment> find(UUID workspaceId, UUID id);
}
