package com.releaseguard.core.requirement;

import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

interface RequirementVersionRepository extends JpaRepository<RequirementVersion, UUID> {

    RequirementVersion findByRequirementIdAndVersionNumber(UUID requirementId, int versionNumber);

    Page<RequirementVersion> findByRequirementId(UUID requirementId, Pageable page);
}
