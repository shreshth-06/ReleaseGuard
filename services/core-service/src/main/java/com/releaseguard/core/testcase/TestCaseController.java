package com.releaseguard.core.testcase;

import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.common.Paging;
import java.util.List;
import java.util.Map;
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
@RequestMapping("/api/v1/test-cases")
class TestCaseController {

    record Decision(Long version, String reason) {
    }

    record Approval(Long version) {
    }

    record Bulk(List<TestCaseService.BulkItem> items) {
    }

    private final TestCaseService service;

    TestCaseController(TestCaseService service) {
        this.service = service;
    }

    @GetMapping
    Paging.Result<TestCases.Row> list(@AuthenticationPrincipal CurrentUser user, @RequestParam(required = false) UUID projectId,
                                      @RequestParam(required = false) UUID environmentId,
                                      @RequestParam(required = false) UUID requirementId, @RequestParam(required = false) String q,
                                      @RequestParam(required = false) String status, @RequestParam(required = false) String priority,
                                      @RequestParam(required = false) String testType, @RequestParam(required = false) Integer page,
                                      @RequestParam(required = false) Integer size, @RequestParam(required = false) String sort) {
        return service.list(user, new TestCases.Filter(projectId, environmentId, requirementId, q, status, priority, testType), page, size, sort);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    TestCaseService.View create(@AuthenticationPrincipal CurrentUser user, @RequestBody TestCaseService.Input input) {
        return service.create(user, input);
    }

    @GetMapping("/{id}")
    TestCaseService.View get(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.view(user, id);
    }

    @PatchMapping("/{id}/draft")
    TestCaseService.View edit(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @RequestBody TestCaseService.Input input) {
        return service.edit(user, id, input);
    }

    @GetMapping("/{id}/versions")
    List<TestCases.Version> versions(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.versions(user, id);
    }

    @PostMapping("/{id}/versions/{versionId}/approve")
    TestCaseService.View approve(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @PathVariable UUID versionId,
                                 @RequestBody Approval approval) {
        return service.approve(user, id, versionId, approval.version());
    }

    @PostMapping("/{id}/versions/{versionId}/reject")
    TestCaseService.View reject(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @PathVariable UUID versionId,
                                @RequestBody Decision decision) {
        return service.reject(user, id, versionId, decision.version(), decision.reason());
    }

    @PostMapping("/{id}/archive")
    TestCaseService.View archive(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @RequestBody Approval approval) {
        return service.archive(user, id, approval.version());
    }

    @PostMapping("/bulk-approve")
    Map<String, Integer> approveAll(@AuthenticationPrincipal CurrentUser user, @RequestBody Bulk bulk) {
        return Map.of("approved", service.approveAll(user, bulk.items()));
    }
}
