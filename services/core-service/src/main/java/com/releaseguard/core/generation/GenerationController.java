package com.releaseguard.core.generation;

import com.releaseguard.core.auth.CurrentUser;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class GenerationController {

    private final GenerationService service;

    GenerationController(GenerationService service) {
        this.service = service;
    }

    @PostMapping("/requirements/{id}/generate-tests")
    @ResponseStatus(HttpStatus.ACCEPTED)
    GenerationService.Started start(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @RequestBody GenerationService.Input input) {
        return service.start(user, id, input);
    }

    @GetMapping("/requirements/{id}/coverage")
    GenerationService.Coverage coverage(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.coverage(user, id);
    }

    @GetMapping("/generation-jobs/{id}")
    Jobs.View get(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.view(user, id);
    }

    @PostMapping("/generation-jobs/{id}/cancel")
    Jobs.View cancel(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.cancel(user, id);
    }
}
