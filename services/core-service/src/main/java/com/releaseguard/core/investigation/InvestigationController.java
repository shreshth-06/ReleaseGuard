package com.releaseguard.core.investigation;

import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.investigation.Investigations.Row;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class InvestigationController {

    private final InvestigationService service;

    InvestigationController(InvestigationService service) {
        this.service = service;
    }

    @PostMapping("/test-results/{id}/investigation")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Row start(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.start(user, id);
    }

    @GetMapping("/investigations")
    InvestigationService.Page list(@AuthenticationPrincipal CurrentUser user, InvestigationService.Query query, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return service.list(user, query, page, size);
    }

    @GetMapping("/investigations/{id}")
    InvestigationService.Detail get(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.view(user, id);
    }

    @PostMapping("/investigations/{id}/review")
    InvestigationService.Detail review(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @RequestBody InvestigationService.Review input) {
        return service.review(user, id, input);
    }

    @PostMapping("/investigations/{id}/dismiss")
    InvestigationService.Detail dismiss(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @RequestBody InvestigationService.Dismissal input) {
        return service.dismiss(user, id, input);
    }

    @PostMapping("/investigations/{id}/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Row retry(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.retry(user, id);
    }
}
