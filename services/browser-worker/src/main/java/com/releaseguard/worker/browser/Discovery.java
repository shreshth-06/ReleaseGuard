package com.releaseguard.worker.browser;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.PlaywrightException;
import com.microsoft.playwright.Response;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

public final class Discovery {

    public record PageResult(String route, String stateKey, List<Map<String, Object>> elements, String errorCode, boolean failed) {
    }

    private final BrowserSession session;
    private final Secrets secrets;

    public Discovery(BrowserSession session, Secrets secrets) {
        this.session = session;
        this.secrets = secrets;
    }

    public PageResult route(String route, int firstKey) {
        return read(route, "anonymous", null, firstKey);
    }

    public PageResult journey(String stateKey, JsonNode steps, int firstKey) {
        return read(steps.path(0).path("relativePath").asString("/"), stateKey, steps, firstKey);
    }

    private PageResult read(String route, String stateKey, JsonNode steps, int firstKey) {
        Page page = null;
        try {
            page = session.open(false);
            if (steps == null) {
                Response response = session.visit(page, route, false);
                if (!String.valueOf(response.headerValue("content-type")).startsWith("text/html")) {
                    throw new Refused("NOT_A_PAGE");
                }
                session.settle(page);
                if (!same(session.path(page), route)) {
                    throw new Refused("ROUTE_MOVED");
                }
            } else {
                new JourneyRunner(session, secrets).run(page, steps);
                route = session.path(page);
            }
            var found = new PageInspector(page, secrets).inspect(route, stateKey, firstKey);
            session.check(page);
            return new PageResult(route, stateKey, found.elements(), found.limited() ? "ELEMENT_LIMIT_REACHED" : null, false);
        } catch (Refused | PlaywrightException e) {
            return new PageResult(route, stateKey, List.of(), session.problem(e).code(), true);
        } finally {
            if (page != null) {
                session.end(page);
            }
        }
    }

    private static boolean same(String a, String b) {
        return a.replaceAll("/+$", "").equals(b.replaceAll("/+$", ""));
    }
}
