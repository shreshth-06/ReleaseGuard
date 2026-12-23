package com.releaseguard.core.requirement;

import com.releaseguard.core.audit.AuditService;
import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.common.ApiException;
import com.releaseguard.core.project.Projects;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class Requirements {

    public record Criterion(UUID id, String key, String description) {
    }

    public record Current(UUID id, String displayKey, UUID projectId, RequirementStatus status, int revision, UUID versionId,
                          String title, String description) {
    }

    private final JdbcClient jdbc;
    private final Projects projects;
    private final AuditService audit;

    Requirements(JdbcClient jdbc, Projects projects, AuditService audit) {
        this.jdbc = jdbc;
        this.projects = projects;
        this.audit = audit;
    }

    private Current find(CurrentUser user, UUID id, String lock) {
        return jdbc.sql("""
                SELECT r.id, r.display_key, r.project_id, r.status, r.current_version AS revision, v.id AS version_id, v.title, v.description
                FROM requirements r JOIN projects p ON p.id = r.project_id
                JOIN requirement_versions v ON v.requirement_id = r.id AND v.version_number = r.current_version
                WHERE r.id = ? AND p.workspace_id = ? AND r.archived_at IS NULL""" + lock).params(id, user.workspaceId())
                .query(Current.class).optional().orElseThrow(ApiException::notFound);
    }

    @Transactional(readOnly = true)
    public Current get(CurrentUser user, UUID id) {
        return find(user, id, "");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Current lock(CurrentUser user, UUID id) {
        projects.getWritable(user, find(user, id, "").projectId());
        jdbc.sql("SELECT id FROM requirements WHERE id = ? FOR UPDATE").param(id).query(UUID.class).single();
        return find(user, id, "");
    }

    public List<Criterion> criteria(UUID versionId) {
        return jdbc.sql("SELECT id, criterion_key AS key, description FROM acceptance_criteria WHERE requirement_version_id = ? ORDER BY sequence_no")
                .param(versionId).query(Criterion.class).list();
    }

    public List<Criterion> criteriaOf(UUID requirement, int revision) {
        return criteria(jdbc.sql("SELECT id FROM requirement_versions WHERE requirement_id = ? AND version_number = ?").params(requirement, revision)
                .query(UUID.class).single());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void testsGenerated(CurrentUser user, Current requirement) {
        if (requirement.status() == RequirementStatus.READY_FOR_GENERATION) {
            change(user, requirement, RequirementStatus.TESTS_GENERATED);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void reviewed(CurrentUser user, UUID id, boolean review) {
        Current requirement = lock(user, id);
        if (requirement.status() == RequirementStatus.DRAFT || !review && requirement.status() != RequirementStatus.ACCEPTED) {
            return;
        }
        boolean covered = jdbc.sql("""
                SELECT NOT EXISTS (SELECT 1 FROM acceptance_criteria a WHERE a.requirement_version_id = ? AND NOT EXISTS (
                    SELECT 1 FROM test_case_criteria l JOIN test_case_versions v ON v.id = l.test_case_version_id
                    JOIN test_cases c ON c.id = v.test_case_id AND c.current_version_number = v.version_number
                    WHERE l.acceptance_criterion_id = a.id AND c.status = 'APPROVED'))""")
                .param(requirement.versionId()).query(Boolean.class).single();
        change(user, requirement, covered ? RequirementStatus.ACCEPTED : RequirementStatus.IN_REVIEW);
    }

    private void change(CurrentUser user, Current requirement, RequirementStatus status) {
        if (status != requirement.status()) {
            jdbc.sql("UPDATE requirements SET status = ?, updated_at = now() WHERE id = ?").params(status.name(), requirement.id()).update();
            audit.record(user, requirement.projectId(), "REQUIREMENT", requirement.id(), "REQUIREMENT_STATUS_CHANGED",
                    Map.of("status", requirement.status()), Map.of("status", status));
        }
    }
}
