package com.releaseguard.core.workspace;

import com.releaseguard.core.auth.Accounts;
import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.workspace.WorkspaceService.WorkspaceView;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class WorkspaceController {

    private final WorkspaceService workspaces;
    private final MemberService members;
    private final Accounts accounts;

    WorkspaceController(WorkspaceService workspaces, MemberService members, Accounts accounts) {
        this.workspaces = workspaces;
        this.members = members;
        this.accounts = accounts;
    }

    @GetMapping("/workspaces")
    List<Accounts.Membership> list(@AuthenticationPrincipal CurrentUser user) {
        return accounts.workspaces(user.id());
    }

    @GetMapping("/settings/workspace")
    WorkspaceView settings(@AuthenticationPrincipal CurrentUser user) {
        return workspaces.view(user);
    }

    @PatchMapping("/settings/workspace")
    WorkspaceView update(@AuthenticationPrincipal CurrentUser user, @RequestBody WorkspaceService.Change change) {
        return workspaces.update(user, change);
    }

    @GetMapping("/workspaces/{id}/members")
    List<MemberService.View> members(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return members.list(user, id);
    }

    @PostMapping("/workspaces/{id}/members")
    @ResponseStatus(HttpStatus.CREATED)
    MemberService.View add(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id,
                           @RequestBody MemberService.Invitation invitation) {
        return members.add(user, id, invitation);
    }

    @PatchMapping("/workspaces/{id}/members/{memberId}")
    MemberService.View change(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id,
                              @PathVariable UUID memberId, @RequestBody MemberService.Change change) {
        return members.change(user, id, memberId, change);
    }
}
