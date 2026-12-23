package com.releaseguard.core.auth;

import com.releaseguard.core.audit.AuditService;
import com.releaseguard.core.common.CorrelationIdFilter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class AdministratorRecovery {

    static final UUID OPERATOR = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String OPERATOR_EMAIL = "server-operator@releaseguard.invalid";

    private record Membership(UUID id, UUID workspaceId) {
    }

    private final JdbcClient jdbc;
    private final Passwords passwords;
    private final AuditService audit;

    AdministratorRecovery(JdbcClient jdbc, Passwords passwords, AuditService audit) {
        this.jdbc = jdbc;
        this.passwords = passwords;
        this.audit = audit;
    }

    @Transactional
    String recover(String emailInput) {
        String email = emailInput.strip().toLowerCase(Locale.ROOT);
        UUID user = jdbc.sql("SELECT id FROM users WHERE email = ? AND status <> 'DISABLED' FOR UPDATE").param(email)
                .query(UUID.class).optional().orElseThrow(AdministratorRecovery::refused);
        List<Membership> workspaces = jdbc.sql("SELECT id, workspace_id FROM workspace_memberships "
                        + "WHERE user_id = ? AND role = 'ADMIN' AND status = 'ACTIVE' ORDER BY workspace_id").param(user)
                .query((row, n) -> new Membership(row.getObject(1, UUID.class), row.getObject(2, UUID.class))).list();
        if (workspaces.isEmpty()) {
            throw refused();
        }
        jdbc.sql("INSERT INTO users (id, email, display_name, password_hash, status, created_at, updated_at) "
                + "VALUES (?, ?, 'Server operator', ?, 'DISABLED', now(), now()) ON CONFLICT (id) DO NOTHING")
                .params(OPERATOR, OPERATOR_EMAIL, passwords.hash(passwords.temporary())).update();
        String temporary = passwords.temporary();
        jdbc.sql("UPDATE users SET password_hash = ?, credential_version = credential_version + 1, status = 'INVITED', "
                + "updated_at = now() WHERE id = ?").params(passwords.hash(temporary), user).update();
        MDC.put(CorrelationIdFilter.KEY, UUID.randomUUID().toString());
        try {
            for (Membership m : workspaces) {
                var operator = new CurrentUser(OPERATOR, OPERATOR_EMAIL, "Server operator", false, m.workspaceId(), Role.ADMIN);
                audit.record(operator, null, "MEMBER", m.id(), "ADMINISTRATOR_RECOVERED", null,
                        Map.of("account", email, "method", "Server command"));
            }
        } finally {
            MDC.remove(CorrelationIdFilter.KEY);
        }
        return temporary;
    }

    private static IllegalArgumentException refused() {
        return new IllegalArgumentException("This is not an active administrator. Nothing was changed.");
    }
}
