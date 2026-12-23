package com.releaseguard.core.project;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;

interface ProjectRepository extends JpaRepository<Project, UUID>, JpaSpecificationExecutor<Project> {

    Optional<Project> findByWorkspaceIdAndId(UUID workspaceId, UUID id);

    @Query(nativeQuery = true, value = """
            UPDATE projects SET last_requirement_number = last_requirement_number + 1
            WHERE id = :id AND status <> 'ARCHIVED' RETURNING last_requirement_number""")
    Optional<Integer> nextRequirementNumber(UUID id);
}
