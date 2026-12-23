package com.releaseguard.core;

import static org.hamcrest.Matchers.blankOrNullString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.releaseguard.core.auth.Sessions;
import com.releaseguard.core.common.CorrelationIdFilter;
import com.releaseguard.core.config.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@WebMvcTest(controllers = ApiShellTest.Probe.class)
@Import({SecurityConfig.class, CorrelationIdFilter.class, ApiShellTest.Probe.class})
class ApiShellTest {

    @Autowired
    MockMvc mvc;
    @MockitoBean
    Sessions sessions;

    @RestController
    static class Probe {
        @GetMapping("/api/v1/probe")
        String probe() {
            return "must never be reachable";
        }
    }

    @Test
    void businessPathsAreDeniedWithTheStandardError() throws Exception {
        mvc.perform(get("/api/v1/probe"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.fieldErrors").isArray())
                .andExpect(jsonPath("$.correlationId").value(not(blankOrNullString())))
                .andExpect(jsonPath("$.timestamp").isString());
    }

    @Test
    void diagnosticsAreClosedOutsideTheLocalProfile() throws Exception {
        mvc.perform(get("/internal/diagnostics/pings/00000000-0000-0000-0000-000000000001"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/diagnostics/pings")).andExpect(status().is4xxClientError());
    }

    @Test
    void keepsAValidCorrelationId() throws Exception {
        String id = "11111111-2222-4333-8444-555555555555";
        mvc.perform(get("/api/v1/probe").header("X-Correlation-ID", id))
                .andExpect(header().string("X-Correlation-ID", id))
                .andExpect(jsonPath("$.correlationId").value(id));
    }

    @Test
    void replacesAnInvalidCorrelationId() throws Exception {
        mvc.perform(get("/api/v1/probe").header("X-Correlation-ID", "forged log line"))
                .andExpect(header().string("X-Correlation-ID", not("forged log line")));
    }
}
