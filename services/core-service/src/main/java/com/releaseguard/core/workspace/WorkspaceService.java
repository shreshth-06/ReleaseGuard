package com.releaseguard.core.workspace;

import com.releaseguard.core.audit.AuditService;
import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.auth.Role;
import com.releaseguard.core.common.ApiException;
import com.releaseguard.core.common.Checks;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WorkspaceService {

    public record WorkspaceView(UUID id, String name, String timezone, int runTimeoutMinutes, int stepTimeoutSeconds,
                                long version) {
        static WorkspaceView of(Workspace w) {
            return new WorkspaceView(w.id, w.name, w.timezone, w.runTimeoutMinutes, w.stepTimeoutSeconds, w.version);
        }
    }

    record Change(String name, String timezone, Integer runTimeoutMinutes, Integer stepTimeoutSeconds, Long version) {
    }

    private final WorkspaceRepository workspaces;
    private final AuditService audit;

    WorkspaceService(WorkspaceRepository workspaces, AuditService audit) {
        this.workspaces = workspaces;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public WorkspaceView view(CurrentUser user) {
        return WorkspaceView.of(workspaces.findById(user.workspaceId()).orElseThrow(ApiException::notFound));
    }

    @Transactional
    WorkspaceView update(CurrentUser user, Change change) {
        user.require(Role.ADMIN);
        Checks checks = new Checks();
        String name = checks.line("name", change.name(), 3, 80);
        String zone = checks.line("timezone", change.timezone(), 1, 64);
        if (!zone.isEmpty() && !ZoneId.getAvailableZoneIds().contains(zone)) {
            checks.reject("timezone", "INVALID_VALUE", "Choose a time zone such as Europe/London.");
        }
        int run = checks.number("runTimeoutMinutes", change.runTimeoutMinutes(), 1, 30);
        int step = checks.number("stepTimeoutSeconds", change.stepTimeoutSeconds(), 1, 60);
        checks.version(change.version());
        checks.done();
        Workspace workspace = workspaces.findById(user.workspaceId()).orElseThrow(ApiException::notFound);
        if (!Objects.equals(workspace.version, change.version())) {
            throw ApiException.stale();
        }
        var before = workspace.auditView();
        workspace.name = name;
        workspace.timezone = zone;
        workspace.runTimeoutMinutes = run;
        workspace.stepTimeoutSeconds = step;
        var after = workspace.auditView();
        if (!before.equals(after)) {
            workspace.updatedAt = Instant.now();
            audit.record(user, null, "WORKSPACE", workspace.id, "SETTINGS_CHANGED", before, after);
            workspaces.saveAndFlush(workspace);
        }
        return WorkspaceView.of(workspace);
    }
}
