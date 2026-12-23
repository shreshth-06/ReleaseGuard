package com.releaseguard.core.requirement;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;

interface RequirementRepository extends JpaRepository<Requirement, UUID>, JpaSpecificationExecutor<Requirement> {

    @Query("""
            select r from Requirement r join fetch r.project p
            where r.id = :id and p.workspaceId = :workspaceId and r.archivedAt is null""")
    Optional<Requirement> find(UUID workspaceId, UUID id);

    @Override
    @EntityGraph(attributePaths = "project")
    Page<Requirement> findAll(Specification<Requirement> filter, Pageable page);

    @Query(nativeQuery = true, value = "SELECT (SELECT count(*) FROM test_cases WHERE requirement_id = :id) + (SELECT count(*) FROM generation_jobs WHERE requirement_id = :id)")
    long countTests(UUID id);
}
