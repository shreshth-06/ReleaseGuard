package com.releaseguard.core.workspace;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class People {

    private final JdbcClient jdbc;

    People(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Map<UUID, String> names(Collection<UUID> ids) {
        Map<UUID, String> names = new HashMap<>();
        if (!ids.isEmpty()) {
            jdbc.sql("SELECT id, display_name FROM users WHERE id IN (:ids)").param("ids", Set.copyOf(ids))
                    .query((row, n) -> names.put(row.getObject("id", UUID.class), row.getString("display_name"))).list();
        }
        return names;
    }

    public record Person(UUID id, String displayName) {
    }

    public java.util.List<Person> activeMembers(UUID workspaceId) {
        return jdbc.sql("""
                SELECT u.id, u.display_name FROM workspace_memberships m JOIN users u ON u.id = m.user_id
                WHERE m.workspace_id = ? AND m.status = 'ACTIVE' AND u.status <> 'DISABLED' ORDER BY lower(u.display_name), u.id""").param(workspaceId).query(Person.class).list();
    }

    public boolean isActiveMember(UUID workspaceId, UUID userId) {
        return jdbc.sql("""
                SELECT count(*) FROM workspace_memberships m JOIN users u ON u.id = m.user_id
                WHERE m.workspace_id = ? AND m.user_id = ? AND m.status = 'ACTIVE' AND u.status <> 'DISABLED'""")
                .params(workspaceId, userId).query(Long.class).single() == 1;
    }
}
