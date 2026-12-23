package com.releaseguard.core.requirement;

import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.common.Paging;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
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
@RequestMapping("/api/v1/requirements")
class RequirementController {

    private final RequirementService service;

    RequirementController(RequirementService service) {
        this.service = service;
    }

    @GetMapping
    Paging.Result<RequirementService.Row> list(
            @AuthenticationPrincipal CurrentUser user,
            @RequestParam(required = false) UUID projectId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate updatedFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate updatedTo,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String sort) {
        return service.list(user, new RequirementService.Filter(projectId, q, status, priority, updatedFrom, updatedTo),
                page, size, sort);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    RequirementService.View create(@AuthenticationPrincipal CurrentUser user,
                                   @RequestBody RequirementService.Input input) {
        return service.create(user, input);
    }

    @GetMapping("/{id}")
    RequirementService.View get(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.view(user, id);
    }

    @GetMapping("/{id}/versions")
    Paging.Result<RequirementService.Revision> revisions(@AuthenticationPrincipal CurrentUser user,
                                                         @PathVariable UUID id,
                                                         @RequestParam(required = false) Integer page,
                                                         @RequestParam(required = false) Integer size) {
        return service.revisions(user, id, page, size);
    }

    @PatchMapping("/{id}")
    RequirementService.View update(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id,
                                   @RequestBody RequirementService.Input input) {
        return service.update(user, id, input);
    }

    @PostMapping("/{id}/mark-ready")
    RequirementService.View markReady(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.markReady(user, id);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        service.delete(user, id);
    }
}
