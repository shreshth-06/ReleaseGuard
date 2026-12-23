package com.releaseguard.core.run;

import com.releaseguard.core.auth.CurrentUser;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/v1")
class RunController {

    private static final String KEY = "Idempotency-Key";
    private final RunService service;
    private final Evidence evidence;

    RunController(RunService service, Evidence evidence) {
        this.service = service;
        this.evidence = evidence;
    }

    @GetMapping("/test-runs")
    RunService.Page list(@AuthenticationPrincipal CurrentUser user, RunService.Query query, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return service.list(user, query, page, size);
    }

    @PostMapping("/test-runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    RunService.Accepted start(@AuthenticationPrincipal CurrentUser user, @RequestHeader(name = KEY, required = false) String key, @RequestBody RunService.Input input) {
        return service.start(user, key, input);
    }

    @GetMapping("/test-runs/export")
    ResponseEntity<String> export(@AuthenticationPrincipal CurrentUser user, RunService.Query query) {
        return ResponseEntity.ok().contentType(new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("test-runs.csv").build().toString()).body(service.export(user, query));
    }

    @GetMapping("/test-runs/{id}")
    RunService.Detail get(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.view(user, id);
    }

    @PostMapping("/test-runs/{id}/cancel")
    @ResponseStatus(HttpStatus.ACCEPTED)
    RunService.Detail cancel(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.cancel(user, id);
    }

    @PostMapping("/test-runs/{id}/rerun")
    @ResponseStatus(HttpStatus.ACCEPTED)
    RunService.Accepted rerun(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @RequestHeader(name = KEY, required = false) String key) {
        return service.rerun(user, id, key);
    }

    @GetMapping(path = "/test-runs/{id}/events", produces = {MediaType.TEXT_EVENT_STREAM_VALUE, MediaType.APPLICATION_JSON_VALUE})
    SseEmitter events(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.events(user, id);
    }

    @GetMapping("/test-results/{id}")
    RunService.Result result(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.result(user, id);
    }

    @PostMapping("/test-results/{id}/classification")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Classifications.Classification classify(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.classify(user, id);
    }

    @GetMapping("/test-results/{id}/steps")
    List<Runs.StepRow> steps(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.steps(user, id);
    }

    @GetMapping("/artifacts/{id}")
    Runs.Artifact artifact(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return evidence.find(user, id);
    }

    @GetMapping("/artifacts/{id}/download")
    void download(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, jakarta.servlet.http.HttpServletResponse response) throws java.io.IOException {
        evidence.send(user, id, response);
    }
}
