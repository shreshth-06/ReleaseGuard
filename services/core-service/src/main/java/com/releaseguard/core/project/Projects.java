package com.releaseguard.core.project;

import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.common.ApiException;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class Projects {

    private final ProjectRepository repository;

    Projects(ProjectRepository repository) {
        this.repository = repository;
    }

    public Project get(CurrentUser user, UUID id) {
        return repository.findByWorkspaceIdAndId(user.workspaceId(), id).orElseThrow(ApiException::notFound);
    }

    public Project getWritable(CurrentUser user, UUID id) {
        Project project = get(user, id);
        requireWritable(project);
        return project;
    }

    public void requireWritable(Project project) {
        if (project.status == ProjectStatus.ARCHIVED) {
            throw archived();
        }
    }

    public int nextRequirementNumber(Project project) {
        return repository.nextRequirementNumber(project.id).orElseThrow(Projects::archived);
    }

    public void connection(Project project, boolean failing) {
        if (project.status != ProjectStatus.ARCHIVED) {
            project.status = failing ? ProjectStatus.CONNECTION_ERROR : ProjectStatus.ACTIVE;
        }
    }

    private static ApiException archived() {
        return ApiException.conflict("PROJECT_ARCHIVED", "This project is archived and read-only. Restore it first.");
    }
}
