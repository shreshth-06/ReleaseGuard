package com.releaseguard.core.discovery;

import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.common.Paging;
import com.releaseguard.core.worker.WorkerTask;
import java.util.List;
import java.util.UUID;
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
@RequestMapping("/api/v1")
class DiscoveryController {

    private final DiscoveryService service;
    private final JourneyService journeys;

    DiscoveryController(DiscoveryService service, JourneyService journeys) {
        this.service = service;
        this.journeys = journeys;
    }

    @PostMapping("/environments/{id}/connection-check")
    @ResponseStatus(HttpStatus.ACCEPTED)
    WorkerTask check(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.checkConnection(user, id);
    }

    @PostMapping("/projects/{id}/connection-check")
    @ResponseStatus(HttpStatus.ACCEPTED)
    List<WorkerTask> checkProject(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.checkProject(user, id);
    }

    @GetMapping("/environments/{id}/discoveries")
    List<DiscoveryService.View> list(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.list(user, id);
    }

    @PostMapping("/environments/{id}/discoveries")
    @ResponseStatus(HttpStatus.ACCEPTED)
    DiscoveryService.View start(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.start(user, id);
    }

    @GetMapping("/discoveries/{id}")
    DiscoveryService.View get(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.view(user, id);
    }

    @GetMapping("/discoveries/{id}/elements")
    Paging.Result<Discoveries.Element> elements(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id,
                                                @RequestParam(required = false) String route,
                                                @RequestParam(required = false) String stateKey,
                                                @RequestParam(required = false) String verification,
                                                @RequestParam(required = false) String q,
                                                @RequestParam(required = false) Integer page,
                                                @RequestParam(required = false) Integer size) {
        return service.elements(user, id, route, stateKey, verification, q, page, size);
    }

    @GetMapping("/environments/{id}/journeys")
    List<JourneyService.View> journeys(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return journeys.list(user, id);
    }

    @PostMapping("/environments/{id}/journeys")
    @ResponseStatus(HttpStatus.CREATED)
    JourneyService.View create(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @RequestBody JourneyService.Input input) {
        return journeys.create(user, id, input);
    }

    @PatchMapping("/journeys/{id}")
    JourneyService.View update(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @RequestBody JourneyService.Input input) {
        return journeys.update(user, id, input);
    }

    record Approval(Long version) {
    }

    @PostMapping("/journeys/{id}/approve")
    JourneyService.View approve(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @RequestBody Approval approval) {
        return journeys.approve(user, id, approval.version());
    }

    @DeleteMapping("/journeys/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        journeys.delete(user, id);
    }
}
