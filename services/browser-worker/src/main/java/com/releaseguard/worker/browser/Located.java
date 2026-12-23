package com.releaseguard.worker.browser;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

public record Located(String strategy, String role, String value) {

    static Located byRole(String role, String name) {
        return new Located("ROLE", role, name);
    }

    Locator on(Page page) {
        return switch (strategy) {
            case "ROLE" -> {
                AriaRole known;
                try {
                    known = AriaRole.valueOf(role.toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    throw new Refused("ROLE_UNKNOWN");
                }
                yield page.getByRole(known, new Page.GetByRoleOptions().setName(value).setExact(true));
            }
            case "LABEL" -> page.getByLabel(value, new Page.GetByLabelOptions().setExact(true));
            case "PLACEHOLDER" -> page.getByPlaceholder(value, new Page.GetByPlaceholderOptions().setExact(true));
            case "TEXT" -> page.getByText(value, new Page.GetByTextOptions().setExact(true));
            case "TEST_ID" -> page.getByTestId(value);
            default -> throw new Refused("STRATEGY_UNKNOWN");
        };
    }

    Map<String, Object> contract() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("strategy", strategy);
        if (role != null) {
            map.put("role", role);
        }
        map.put("value", value);
        map.put("exact", true);
        return map;
    }
}
