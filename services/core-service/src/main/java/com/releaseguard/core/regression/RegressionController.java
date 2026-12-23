package com.releaseguard.core.regression;

import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.run.RunService.Accepted;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/regression")
class RegressionController {

    private final RegressionService service;

    RegressionController(RegressionService service) {
        this.service = service;
    }

    @GetMapping("/recommendations")
    RegressionService.View recommend(@AuthenticationPrincipal CurrentUser user, @RequestParam(required = false) UUID bugId, @RequestParam(required = false) UUID requirementId,
                                     @RequestParam(required = false) UUID testCaseId, @RequestParam(required = false) UUID environmentId) {
        return service.recommend(user, bugId, requirementId, testCaseId, environmentId);
    }

    @PostMapping("/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Accepted start(@AuthenticationPrincipal CurrentUser user, @RequestHeader(name = "Idempotency-Key", required = false) String key, @RequestBody RegressionService.Input input) {
        return service.start(user, key, input);
    }
}
