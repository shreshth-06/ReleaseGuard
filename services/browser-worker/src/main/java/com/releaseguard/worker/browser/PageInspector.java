package com.releaseguard.worker.browser;

import com.microsoft.playwright.ElementHandle;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import tools.jackson.databind.json.JsonMapper;

final class PageInspector {

    static final int MAX_ELEMENTS = 300;
    private static final int MAX_NAME = 200;
    private static final String CANDIDATES = "a[href],button,input:not([type=hidden]),select,textarea,summary,[role],"
            + "[contenteditable=true],[data-testid],h1,h2,h3,h4,h5,h6,img[alt],p,li,dt,dd,td,th,span,div,strong,em,small,output";
    private static final String READ = """
            (elements) => elements.map((el, index) => {
              const line = (text) => (text || '').replace(/\\s+/g, ' ').trim().slice(0, 600);
              const field = el.matches('input,select,textarea,[contenteditable=true]');
              const usable = el.matches('a[href],button,input,select,textarea,summary,[role],[contenteditable=true]');
              const named = usable || el.matches('h1,h2,h3,h4,h5,h6,img[alt]');
              const testId = el.getAttribute('data-testid') || '';
              const own = line([...el.childNodes].filter((n) => n.nodeType === 3).map((n) => n.data).join(' '));
              const seen = el.getClientRects().length > 0 && el.checkVisibility({visibilityProperty: true});
              if (!seen || !(named || testId || own)) return null;
              return {index, named, first: named || testId !== '', testId: testId.slice(0, 600),
                placeholder: line(el.getAttribute('placeholder')),
                label: line(el.labels && el.labels[0] ? el.labels[0].innerText : el.getAttribute('aria-label')),
                text: field ? '' : line(el.innerText)};
            }).filter(Boolean)""";
    private static final String COUNT = "(found, wanted) => [found.length, found.includes(wanted) ? 1 : 0]";
    private static final Pattern ROLE = Pattern.compile("([a-z]+)(?: (\"(?:[^\"\\\\]|\\\\.)*\"))?.*", Pattern.DOTALL);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    record Found(List<Map<String, Object>> elements, boolean limited) {
    }

    private final Page page;
    private final Secrets secrets;

    PageInspector(Page page, Secrets secrets) {
        this.page = page;
        this.secrets = secrets;
    }

    Found inspect(String route, String stateKey, int firstKey) {
        Locator all = page.locator(CANDIDATES);
        List<ElementHandle> handles = all.elementHandles();
        @SuppressWarnings("unchecked")
        var seen = (List<Map<String, Object>>) all.evaluateAll(READ);
        var ordered = new ArrayList<>(seen);
        ordered.sort(java.util.Comparator.comparing(e -> !Boolean.TRUE.equals(e.get("first"))));
        boolean limited = ordered.size() > MAX_ELEMENTS;
        List<Map<String, Object>> elements = new ArrayList<>();
        for (var raw : ordered.subList(0, Math.min(ordered.size(), MAX_ELEMENTS))) {
            int index = ((Number) raw.get("index")).intValue();
            if (index >= handles.size()) {
                continue;
            }
            Map<String, Object> element = new LinkedHashMap<>();
            element.put("elementKey", "EL-%03d".formatted(firstKey + elements.size()));
            element.put("route", route);
            element.put("stateKey", stateKey);
            describe(element, raw, all.nth(index), handles.get(index));
            elements.add(element);
        }
        return new Found(elements, limited);
    }

    private void describe(Map<String, Object> element, Map<String, Object> raw, Locator self, ElementHandle handle) {
        String testId = usable(raw.get("testId"));
        String text = usable(raw.get("text"));
        List<Located> ways = new ArrayList<>();
        if (Boolean.TRUE.equals(raw.get("named"))) {
            String[] aria = roleAndName(self.ariaSnapshot());
            if (aria[0] != null) {
                element.put("role", aria[0]);
                String name = usable(aria[1]);
                if (name != null) {
                    element.put("accessibleName", name);
                    ways.add(Located.byRole(aria[0], name));
                }
            }
        }
        add(ways, "LABEL", usable(raw.get("label")));
        add(ways, "TEST_ID", testId);
        add(ways, "PLACEHOLDER", usable(raw.get("placeholder")));
        add(ways, "TEXT", text);
        if (testId != null) {
            element.put("testId", testId);
        }
        if (text != null) {
            element.put("text", text);
        }
        Located several = null;
        int matches = 0;
        for (Located way : ways) {
            int count;
            try {
                var answer = (List<?>) way.on(page).evaluateAll(COUNT, handle);
                count = ((Number) answer.get(1)).intValue() == 1 ? ((Number) answer.get(0)).intValue() : 0;
            } catch (Refused e) {
                count = 0;
            }
            if (count == 1) {
                element.put("locator", way.contract());
                element.put("matchCount", 1);
                element.put("verification", "VERIFIED");
                return;
            }
            if (count > 1 && several == null) {
                several = way;
                matches = count;
            }
        }
        if (several != null) {
            element.put("locator", several.contract());
        }
        element.put("matchCount", matches);
        element.put("verification", several == null ? "UNVERIFIED" : "AMBIGUOUS");
    }

    private static void add(List<Located> ways, String strategy, String value) {
        if (value != null) {
            ways.add(new Located(strategy, null, value));
        }
    }

    private String usable(Object value) {
        String text = secrets.clean((String) value);
        return text == null || text.length() > MAX_NAME ? null : text;
    }

    static String[] roleAndName(String snapshot) {
        Object parsed;
        try {
            parsed = new Yaml(new SafeConstructor(new LoaderOptions())).load(snapshot);
        } catch (RuntimeException e) {
            return new String[2];
        }
        if (!(parsed instanceof List<?> list) || list.isEmpty()) {
            return new String[2];
        }
        String entry = list.getFirst() instanceof Map<?, ?> map && !map.isEmpty()
                ? String.valueOf(map.keySet().iterator().next()) : String.valueOf(list.getFirst());
        var match = ROLE.matcher(entry);
        if (!match.matches() || match.group(1).equals("text")) {
            return new String[2];
        }
        return new String[] {match.group(1), match.group(2) == null ? null : JSON.readValue(match.group(2), String.class)};
    }
}
