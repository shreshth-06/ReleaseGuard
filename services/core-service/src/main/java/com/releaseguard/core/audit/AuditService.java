package com.releaseguard.core.audit;

import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.auth.Role;
import com.releaseguard.core.common.CorrelationIdFilter;
import com.releaseguard.core.common.Paging;
import com.releaseguard.core.workspace.People;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuditService {

    private static final List<String> LIMITED = List.of("PROJECT", "ENVIRONMENT", "REQUIREMENT", "TEST_CASE", "TEST_RUN", "INVESTIGATION", "BUG");

    public record View(UUID id, String entityType, UUID entityId, String action, String actor,
                       Map<String, Object> before, Map<String, Object> after, UUID correlationId, Instant createdAt) {
    }

    private final AuditRepository events;
    private final People people;

    AuditService(AuditRepository events, People people) {
        this.events = events;
        this.people = people;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(CurrentUser actor, UUID projectId, String entityType, UUID entityId, String action,
                       Map<String, Object> before, Map<String, Object> after) {
        AuditEvent event = new AuditEvent();
        event.workspaceId = actor.workspaceId();
        event.projectId = projectId;
        event.actorId = actor.id();
        event.entityType = entityType;
        event.entityId = entityId;
        event.action = action;
        event.beforeValue = before;
        event.afterValue = after;
        event.correlationId = UUID.fromString(MDC.get(CorrelationIdFilter.KEY));
        event.createdAt = Instant.now();
        events.save(event);
    }

    @Transactional(readOnly = true)
    public Paging.Result<View> list(CurrentUser user, UUID projectId, UUID entityId, Integer page, Integer size) {
        user.require(Role.ADMIN, Role.QA_LEAD, Role.QA_ENGINEER, Role.DEVELOPER);
        Specification<AuditEvent> filter = (event, query, cb) -> cb.equal(event.get("workspaceId"), user.workspaceId());
        if (projectId != null) {
            filter = filter.and((event, query, cb) -> cb.equal(event.get("projectId"), projectId));
        }
        if (entityId != null) {
            filter = filter.and((event, query, cb) -> cb.equal(event.get("entityId"), entityId));
        }
        if (user.role() == Role.DEVELOPER) {
            filter = filter.and((event, query, cb) -> event.get("entityType").in(LIMITED));
        }
        var found = events.findAll(filter,
                Paging.request(page, size, null, Map.of("createdAt", "createdAt"), "createdAt,desc"));
        var names = people.names(found.stream().map(e -> e.actorId).toList());
        return Paging.Result.of(found, e -> new View(e.id, e.entityType, e.entityId, e.action, names.get(e.actorId),
                e.beforeValue, e.afterValue, e.correlationId, e.createdAt));
    }
}
