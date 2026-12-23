package com.releaseguard.core.project;

import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.common.Paging;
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
@RequestMapping("/api/v1/projects")
class ProjectController {

    private final ProjectService service;

    ProjectController(ProjectService service) {
        this.service = service;
    }

    @GetMapping
    Paging.Result<ProjectService.View> list(@AuthenticationPrincipal CurrentUser user,
                                            @RequestParam(required = false) String q,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(required = false) String environment,
                                            @RequestParam(required = false) Integer page,
                                            @RequestParam(required = false) Integer size,
                                            @RequestParam(required = false) String sort) {
        return service.list(user, q, status, environment, page, size, sort);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    ProjectService.View create(@AuthenticationPrincipal CurrentUser user, @RequestBody ProjectService.Input input) {
        return service.create(user, input);
    }

    @GetMapping("/{id}")
    ProjectService.View get(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.view(user, id);
    }

    @PatchMapping("/{id}")
    ProjectService.View update(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id,
                               @RequestBody ProjectService.Input input) {
        return service.update(user, id, input);
    }

    @PostMapping("/{id}/archive")
    ProjectService.View archive(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.archive(user, id);
    }

    @PostMapping("/{id}/restore")
    ProjectService.View restore(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.restore(user, id);
    }
}
