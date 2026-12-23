package com.releaseguard.worker.browser;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.PlaywrightException;
import com.microsoft.playwright.TimeoutError;
import com.microsoft.playwright.options.SelectOption;
import com.microsoft.playwright.options.WaitForSelectorState;
import tools.jackson.databind.JsonNode;

final class JourneyRunner {

    private final BrowserSession session;
    private final Secrets secrets;

    JourneyRunner(BrowserSession session, Secrets secrets) {
        this.session = session;
        this.secrets = secrets;
    }

    void run(Page page, JsonNode steps) {
        for (JsonNode step : steps) {
            String key = step.get("stepKey").asString();
            try {
                perform(page, step);
            } catch (PlaywrightException e) {
                String code = session.problem(e).code();
                throw new Refused(code.equals("TIME_LIMIT_REACHED") ? code : "STEP_" + key + "_FAILED");
            } catch (Refused e) {
                throw new Refused(e.code().equals("TIME_LIMIT_REACHED") ? e.code() : "STEP_" + key + "_" + e.code());
            }
        }
    }

    private void perform(Page page, JsonNode step) {
        double timeout = step.get("timeoutSeconds").asInt() * 1000.0;
        String action = step.get("action").asString();
        if (action.equals("NAVIGATE")) {
            session.visit(page, step.get("relativePath").asString(), false);
            session.settle(page);
            return;
        }
        JsonNode l = step.get("locator");
        Locator target = new Located(l.get("strategy").asString(), l.path("role").asString(null), l.get("value").asString()).on(page);
        try {
            target.first().waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(timeout));
        } catch (TimeoutError e) {
            throw "TIME_LIMIT_REACHED".equals(session.problem(e).code()) ? session.problem(e) : new Refused("NOT_FOUND");
        }
        if (target.count() != 1) {
            throw new Refused("AMBIGUOUS");
        }
        switch (action) {
            case "CLICK" -> target.click(new Locator.ClickOptions().setTimeout(timeout));
            case "FILL" -> target.fill(step.has("valueRef") ? secrets.get(step.get("valueRef").asString())
                    : step.get("literal").asString(), new Locator.FillOptions().setTimeout(timeout));
            case "SELECT_OPTION" -> {
                String value = step.at("/option/value").asString();
                var option = new SelectOption();
                target.selectOption(step.at("/option/by").asString().equals("LABEL") ? option.setLabel(value)
                        : option.setValue(value), new Locator.SelectOptionOptions().setTimeout(timeout));
            }
            case "CHECK" -> target.check(new Locator.CheckOptions().setTimeout(timeout));
            case "UNCHECK" -> target.uncheck(new Locator.UncheckOptions().setTimeout(timeout));
            case "WAIT_FOR_VISIBLE" -> {
            }
            default -> throw new Refused("ACTION_NOT_ALLOWED");
        }
        session.settle(page);
    }
}
