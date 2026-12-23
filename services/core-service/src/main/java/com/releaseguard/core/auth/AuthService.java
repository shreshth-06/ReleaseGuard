package com.releaseguard.core.auth;

import com.releaseguard.core.audit.AuditService;
import com.releaseguard.core.common.ApiException;
import com.releaseguard.core.common.Checks;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    record SignedIn(UUID userId, UUID workspaceId, int credentialVersion) {
    }

    private final Accounts accounts;
    private final Passwords passwords;
    private final LoginThrottle throttle;
    private final AuditService audit;
    private final TransactionTemplate transaction;

    AuthService(Accounts accounts, Passwords passwords, LoginThrottle throttle, AuditService audit,
                TransactionTemplate transaction) {
        this.accounts = accounts;
        this.passwords = passwords;
        this.throttle = throttle;
        this.audit = audit;
        this.transaction = transaction;
    }

    SignedIn signIn(String emailInput, String password, String address) {
        Checks checks = new Checks();
        String email = email(checks, "email", emailInput);
        if (password == null || password.isEmpty()) {
            checks.reject("password", "REQUIRED", "This is required.");
        } else if (password.length() > 128) {
            checks.reject("password", "TOO_LONG", "Use at most 128 characters.");
        }
        checks.done();
        throttle.attempt(email, address);
        var account = accounts.byEmail(email);
        boolean matches = passwords.matches(password, account.map(Accounts.SignIn::passwordHash).orElse(null));
        var workspaces = matches && !account.get().status().equals("DISABLED")
                ? accounts.workspaces(account.get().id()) : java.util.List.<Accounts.Membership>of();
        if (workspaces.isEmpty()) {
            log.warn("Sign-in refused");
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Incorrect email or password.");
        }
        throttle.succeeded(email, address);
        transaction.executeWithoutResult(t -> recordSignIn(account.get().id(), email, workspaces));
        return new SignedIn(account.get().id(), workspaces.getFirst().id(), account.get().credentialVersion());
    }

    private void recordSignIn(UUID user, String email, java.util.List<Accounts.Membership> workspaces) {
        accounts.recordLogin(user);
        for (var workspace : workspaces) {
            var actor = new CurrentUser(user, email, email, false, workspace.id(), workspace.role());
            audit.record(actor, null, "USER", user, "SIGNED_IN", null, Map.of());
        }
    }

    @Transactional
    SignedIn changePassword(CurrentUser user, String current, String replacement, String address) {
        Checks checks = new Checks();
        Passwords.checkNew(checks, "newPassword", replacement);
        if (current == null || current.isEmpty() || current.length() > 128) {
            checks.reject("currentPassword", "REQUIRED", "Enter your current password.");
        } else if (current.equals(replacement)) {
            checks.reject("newPassword", "UNCHANGED", "Choose a password you have not just used.");
        }
        checks.done();
        throttle.attempt(user.email(), address);
        var account = accounts.byId(user.id()).orElseThrow(ApiException::notFound);
        if (!passwords.matches(current, account.passwordHash())) {
            checks.reject("currentPassword", "INCORRECT", "This is not your current password.");
            checks.done();
        }
        throttle.succeeded(user.email(), address);
        if (!accounts.changePassword(user.id(), account.credentialVersion(), passwords.hash(replacement))) {
            throw ApiException.stale();
        }
        audit.record(user, null, "USER", user.id(), "PASSWORD_CHANGED", null, Map.of());
        return new SignedIn(user.id(), user.workspaceId(), account.credentialVersion() + 1);
    }

    int credentialVersionFor(CurrentUser user, UUID workspaceId) {
        boolean member = accounts.workspaces(user.id()).stream().anyMatch(w -> w.id().equals(workspaceId));
        if (!member) {
            throw ApiException.notFound();
        }
        return accounts.byId(user.id()).orElseThrow(ApiException::notFound).credentialVersion();
    }

    public static String email(Checks checks, String field, String value) {
        String email = checks.line(field, value, 1, 254).toLowerCase(Locale.ROOT);
        if (!email.isEmpty() && !email.matches("[^@\\s]+@[^@\\s.]+(\\.[^@\\s.]+)+")) {
            checks.reject(field, "INVALID_EMAIL", "Enter a valid email address.");
        }
        return email;
    }
}
