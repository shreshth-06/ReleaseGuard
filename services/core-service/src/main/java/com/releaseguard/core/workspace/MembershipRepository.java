package com.releaseguard.core.workspace;

import com.releaseguard.core.auth.Role;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface MembershipRepository extends JpaRepository<Membership, UUID> {

    @Query("select m from Membership m join fetch m.user u where m.workspaceId = :workspaceId order by lower(u.displayName), u.id")
    List<Membership> inWorkspace(UUID workspaceId);

    @Query("select m from Membership m join fetch m.user where m.workspaceId = :workspaceId and m.id = :id")
    Optional<Membership> find(UUID workspaceId, UUID id);

    long countByWorkspaceIdAndRoleAndStatus(UUID workspaceId, Role role, Membership.Status status);

    long countByUserId(UUID userId);
}
