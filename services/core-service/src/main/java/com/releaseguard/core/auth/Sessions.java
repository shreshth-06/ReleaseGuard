package com.releaseguard.core.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class Sessions {

    private static final Duration MAXIMUM_AGE = Duration.ofHours(12);
    private final Accounts accounts;
    private final Clock clock;
    private final Duration maximumIdle;

    Sessions(Accounts accounts, Clock clock, @Value("${spring.session.timeout}") Duration maximumIdle) {
        this.accounts = accounts;
        this.clock = clock;
        this.maximumIdle = maximumIdle;
    }

    // Shreshth :: Always a new session ID, so an ID planted before sign-in is worthless.
    void start(HttpServletRequest request, UUID userId, UUID workspaceId, int credentialVersion) {
        end(request);
        HttpSession session = request.getSession(true);
        session.setAttribute("startedAt", clock.millis());
        session.setAttribute("lastSeenAt", clock.millis());
        session.setAttribute("userId", userId.toString());
        session.setAttribute("workspaceId", workspaceId.toString());
        session.setAttribute("credentialVersion", credentialVersion);
    }

    void end(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
    }

    public Optional<CurrentUser> resolve(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null || !(session.getAttribute("userId") instanceof String userId)) {
            return Optional.empty();
        }
        long now = clock.millis();
        boolean expired = !(session.getAttribute("startedAt") instanceof Long startedAt)
                || !(session.getAttribute("lastSeenAt") instanceof Long lastSeenAt)
                || now - startedAt >= MAXIMUM_AGE.toMillis() || now - lastSeenAt >= maximumIdle.toMillis();
        Optional<CurrentUser> user = expired ? Optional.empty() : accounts.current(UUID.fromString(userId),
                UUID.fromString((String) session.getAttribute("workspaceId")),
                (int) session.getAttribute("credentialVersion"));
        if (user.isEmpty()) {
            session.invalidate();
        } else {
            session.setAttribute("lastSeenAt", now);
        }
        return user;
    }
}
