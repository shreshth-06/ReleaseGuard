package com.releaseguard.core.dashboard;

import com.releaseguard.core.auth.CurrentUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/dashboard")
class DashboardController {

    private final DashboardService service;

    DashboardController(DashboardService service) {
        this.service = service;
    }

    @GetMapping("/summary")
    DashboardService.Summary summary(@AuthenticationPrincipal CurrentUser user, DashboardService.Query query) {
        return service.summary(user, query);
    }
}
