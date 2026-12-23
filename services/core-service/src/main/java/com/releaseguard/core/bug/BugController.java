package com.releaseguard.core.bug;

import com.releaseguard.core.auth.CurrentUser;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class BugController {

    private final BugService service;

    BugController(BugService service) {
        this.service = service;
    }

    @GetMapping("/test-results/{id}/bug-draft")
    BugDrafts.Draft draft(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.draft(user, id);
    }

    @PostMapping("/investigations/{id}/create-bug")
    @ResponseStatus(HttpStatus.CREATED)
    Bugs.Detail createFrom(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @RequestBody BugService.Input input) {
        return service.createFrom(user, id, input);
    }

    @GetMapping("/bugs")
    BugService.Page list(@AuthenticationPrincipal CurrentUser user, BugService.Query query, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return service.list(user, query, page, size);
    }

    @PostMapping("/bugs")
    @ResponseStatus(HttpStatus.CREATED)
    Bugs.Detail create(@AuthenticationPrincipal CurrentUser user, @RequestBody BugService.Input input) {
        return service.create(user, input);
    }

    @GetMapping("/bugs/{id}")
    Bugs.Detail get(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.view(user, id);
    }

    @PatchMapping("/bugs/{id}")
    Bugs.Detail edit(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @RequestBody BugService.Edit input) {
        return service.edit(user, id, input);
    }

    @PostMapping("/bugs/{id}/transitions")
    Bugs.Detail move(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @RequestBody BugService.Move input) {
        return service.move(user, id, input);
    }

    @PostMapping("/bugs/{id}/fix-verifications")
    @ResponseStatus(HttpStatus.CREATED)
    Bugs.Detail decideFix(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @RequestBody BugService.FixDecision input) {
        return service.decideFix(user, id, input);
    }

    @PostMapping("/bugs/{id}/notes")
    @ResponseStatus(HttpStatus.CREATED)
    Bugs.Detail note(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @RequestBody BugService.NoteInput input) {
        return service.note(user, id, input);
    }
}
