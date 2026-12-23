package com.releaseguard.core.audit;

import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.common.Paging;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AuditController {

    private final AuditService service;

    AuditController(AuditService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/audit-events")
    Paging.Result<AuditService.View> list(@AuthenticationPrincipal CurrentUser user,
                                          @RequestParam(required = false) UUID projectId,
                                          @RequestParam(required = false) UUID entityId,
                                          @RequestParam(required = false) Integer page,
                                          @RequestParam(required = false) Integer size) {
        return service.list(user, projectId, entityId, page, size);
    }
}
