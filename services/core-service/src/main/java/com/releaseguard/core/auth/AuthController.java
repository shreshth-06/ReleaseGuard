package com.releaseguard.core.auth;

import com.releaseguard.core.workspace.WorkspaceService;
import com.releaseguard.core.workspace.WorkspaceService.WorkspaceView;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
class AuthController {

    record Credentials(String email, String password) {
        @Override
        public String toString() {
            return "Credentials[hidden]";
        }
    }

    record PasswordChange(String currentPassword, String newPassword) {
        @Override
        public String toString() {
            return "PasswordChange[hidden]";
        }
    }

    record Selection(UUID workspaceId) {
    }

    record Person(UUID id, String email, String displayName) {
    }

    record Me(Person user, Role role, boolean mustChangePassword, WorkspaceView workspace,
              List<Accounts.Membership> workspaces) {
    }

    private final AuthService service;
    private final Sessions sessions;
    private final Accounts accounts;
    private final WorkspaceService workspaces;
    private final CookieCsrfTokenRepository csrf;
    private final SourceAddress source;

    AuthController(AuthService service, Sessions sessions, Accounts accounts, WorkspaceService workspaces,
                   CookieCsrfTokenRepository csrf, SourceAddress source) {
        this.service = service;
        this.sessions = sessions;
        this.accounts = accounts;
        this.workspaces = workspaces;
        this.csrf = csrf;
        this.source = source;
    }

    @PostMapping("/login")
    Me login(@RequestBody Credentials body, HttpServletRequest request, HttpServletResponse response) {
        return begin(service.signIn(body.email(), body.password(), source.of(request)), request, response);
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(HttpServletRequest request, HttpServletResponse response) {
        sessions.end(request);
        csrf.saveToken(null, request, response);
    }

    @GetMapping("/me")
    Me me(@AuthenticationPrincipal CurrentUser user) {
        return view(user);
    }

    @PostMapping("/password")
    Me password(@AuthenticationPrincipal CurrentUser user, @RequestBody PasswordChange body,
                HttpServletRequest request, HttpServletResponse response) {
        return begin(service.changePassword(user, body.currentPassword(), body.newPassword(), source.of(request)),
                request, response);
    }

    @PostMapping("/workspace")
    Me select(@AuthenticationPrincipal CurrentUser user, @RequestBody Selection body,
              HttpServletRequest request, HttpServletResponse response) {
        int version = service.credentialVersionFor(user, body.workspaceId());
        return begin(new AuthService.SignedIn(user.id(), body.workspaceId(), version), request, response);
    }

    private Me begin(AuthService.SignedIn signedIn, HttpServletRequest request, HttpServletResponse response) {
        sessions.start(request, signedIn.userId(), signedIn.workspaceId(), signedIn.credentialVersion());
        csrf.saveToken(csrf.generateToken(request), request, response);
        return view(accounts.current(signedIn.userId(), signedIn.workspaceId(), signedIn.credentialVersion())
                .orElseThrow(com.releaseguard.core.common.ApiException::notFound));
    }

    private Me view(CurrentUser user) {
        var person = new Person(user.id(), user.email(), user.displayName());
        return user.mustChangePassword()
                ? new Me(person, user.role(), true, null, List.of())
                : new Me(person, user.role(), false, workspaces.view(user), accounts.workspaces(user.id()));
    }
}
