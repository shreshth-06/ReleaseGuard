package com.releaseguard.core.workspace;

import com.releaseguard.core.audit.AuditService;
import com.releaseguard.core.auth.AuthService;
import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.auth.Passwords;
import com.releaseguard.core.auth.Role;
import com.releaseguard.core.common.ApiException;
import com.releaseguard.core.common.Checks;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class MemberService {

    record Invitation(String email, String displayName, String role) {
    }

    record Change(String role, String status, Boolean resetPassword) {
    }

    record View(UUID id, UUID userId, String displayName, String email, Role role, String status,
                boolean passwordPending, Instant lastLoginAt, String temporaryPassword) {
        static View of(Membership m, String temporaryPassword) {
            return new View(m.id, m.user.id, m.user.displayName, m.user.email, m.role, m.status.name(),
                    m.user.status.equals("INVITED"), m.user.lastLoginAt, temporaryPassword);
        }
    }

    private final WorkspaceRepository workspaces;
    private final MembershipRepository memberships;
    private final UserRepository users;
    private final Passwords passwords;
    private final AuditService audit;

    MemberService(WorkspaceRepository workspaces, MembershipRepository memberships, UserRepository users,
                  Passwords passwords, AuditService audit) {
        this.workspaces = workspaces;
        this.memberships = memberships;
        this.users = users;
        this.passwords = passwords;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    List<View> list(CurrentUser user, UUID workspaceId) {
        user.require(Role.ADMIN, Role.QA_LEAD);
        current(user, workspaceId);
        return memberships.inWorkspace(workspaceId).stream().map(m -> View.of(m, null)).toList();
    }

    @Transactional
    View add(CurrentUser user, UUID workspaceId, Invitation invitation) {
        user.require(Role.ADMIN);
        current(user, workspaceId);
        Checks checks = new Checks();
        String email = AuthService.email(checks, "email", invitation.email());
        String name = checks.line("displayName", invitation.displayName(), 1, 120);
        Role role = checks.choice("role", invitation.role(), Role.class);
        checks.done();
        String temporary = null;
        User person = users.findByEmail(email).orElse(null);
        if (person == null) {
            temporary = passwords.temporary();
            person = new User();
            person.email = email;
            person.displayName = name;
            person.passwordHash = passwords.hash(temporary);
            person.status = "INVITED";
            users.saveAndFlush(person);
        }
        Membership membership = new Membership();
        membership.workspaceId = workspaceId;
        membership.user = person;
        membership.role = role;
        memberships.saveAndFlush(membership);
        audit.record(user, null, "MEMBER", membership.id, "MEMBER_ADDED", null, membership.auditView());
        return View.of(membership, temporary);
    }

    @Transactional
    View change(CurrentUser user, UUID workspaceId, UUID memberId, Change change) {
        user.require(Role.ADMIN);
        current(user, workspaceId);
        workspaces.lock(workspaceId);
        Membership member = memberships.find(workspaceId, memberId).orElseThrow(ApiException::notFound);
        Checks checks = new Checks();
        Role role = change.role() == null ? member.role : checks.choice("role", change.role(), Role.class);
        Membership.Status status = change.status() == null ? member.status
                : checks.choice("status", change.status(), Membership.Status.class);
        checks.done();
        boolean losesAdmin = member.role == Role.ADMIN && member.status == Membership.Status.ACTIVE
                && (role != Role.ADMIN || status != Membership.Status.ACTIVE);
        if (losesAdmin && memberships.countByWorkspaceIdAndRoleAndStatus(workspaceId, Role.ADMIN,
                Membership.Status.ACTIVE) == 1) {
            throw ApiException.conflict("LAST_ADMIN", "A workspace needs at least one active administrator.");
        }
        var before = member.auditView();
        member.role = role;
        member.status = status;
        var after = member.auditView();
        if (!before.equals(after)) {
            member.updatedAt = Instant.now();
            audit.record(user, null, "MEMBER", member.id, "MEMBER_CHANGED", before, after);
        }
        return View.of(member, Boolean.TRUE.equals(change.resetPassword()) ? reset(user, member) : null);
    }

    private String reset(CurrentUser user, Membership member) {
        if (member.user.id.equals(user.id())) {
            throw ApiException.conflict("OWN_PASSWORD", "Change your own password from the account menu.");
        }
        // Shreshth :: Otherwise an administrator here could take over an account in someone else's workspace.
        if (memberships.countByUserId(member.user.id) > 1) {
            throw ApiException.conflict("SHARED_ACCOUNT",
                    "This person also belongs to another workspace, so their password cannot be reset here.");
        }
        String temporary = passwords.temporary();
        member.user.passwordHash = passwords.hash(temporary);
        member.user.credentialVersion++;
        member.user.status = "INVITED";
        member.user.updatedAt = Instant.now();
        audit.record(user, null, "MEMBER", member.id, "PASSWORD_RESET", null, member.auditView());
        return temporary;
    }

    private static void current(CurrentUser user, UUID workspaceId) {
        if (!user.workspaceId().equals(workspaceId)) {
            throw ApiException.notFound();
        }
    }
}
