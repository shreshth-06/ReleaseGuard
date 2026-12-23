package com.releaseguard.worker.browser;

import java.util.Collection;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

public final class Secrets {

    private static final Pattern REF = Pattern.compile("env:(RG_[A-Z0-9_]{1,60})");
    private final Map<String, String> values = new HashMap<>();

    public Secrets(Map<String, String> refs, UnaryOperator<String> environment) {
        refs.forEach((name, ref) -> {
            var match = REF.matcher(ref);
            String value = match.matches() ? environment.apply(match.group(1)) : null;
            if (value != null && !value.isBlank()) {
                values.put(name, value);
            }
        });
    }

    String get(String name) {
        String value = values.get(name);
        if (value == null) {
            throw new Refused("REFERENCE_MISSING");
        }
        return value;
    }

    String clean(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        return all().stream().anyMatch(v -> lower.contains(v.toLowerCase(Locale.ROOT))) ? null : text;
    }

    boolean has(String name) {
        return values.containsKey(name);
    }

    public String redact(String text) {
        String clean = text;
        for (String value : all()) {
            for (String form : SecretScanner.forms(value)) {
                clean = Pattern.compile(Pattern.quote(form), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(clean).replaceAll("[REDACTED]");
            }
        }
        return clean;
    }

    public Collection<String> all() {
        return values.values();
    }
}
