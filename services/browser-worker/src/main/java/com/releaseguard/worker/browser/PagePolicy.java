package com.releaseguard.worker.browser;

import java.util.List;
import java.util.regex.Pattern;

public final class PagePolicy {

    private static final Pattern HIDDEN = Pattern.compile("(?i)%(2e|2f|5c|25|00)|\\\\");

    private final String origin;
    private final List<String> prefixes;
    private final String healthPath;

    public PagePolicy(String origin, List<String> prefixes, String healthPath) {
        this.origin = origin;
        this.prefixes = prefixes.stream().map(PagePolicy::trim).toList();
        this.healthPath = healthPath == null ? null : trim(healthPath);
    }

    boolean sameOrigin(String url) {
        return url.equals(origin) || url.startsWith(origin + "/") || url.startsWith(origin + "?") || url.startsWith(origin + "#");
    }

    public boolean allowsPage(String url) {
        if (!sameOrigin(url)) {
            return false;
        }
        String path = path(url);
        if (HIDDEN.matcher(path).find() || path.contains("//") || List.of(path.split("/")).contains("..") || isHealth(path)) {
            return false;
        }
        String clean = trim(path);
        return prefixes.stream().anyMatch(p -> p.equals("/") || clean.equals(p) || clean.startsWith(p + "/"));
    }

    public boolean isHealth(String path) {
        if (healthPath == null) {
            return false;
        }
        String clean = trim(path).toLowerCase(java.util.Locale.ROOT);
        String health = healthPath.toLowerCase(java.util.Locale.ROOT);
        return clean.equals(health) || !health.equals("/") && clean.startsWith(health + "/");
    }

    String path(String url) {
        String rest = url.substring(origin.length()).split("[?#]", 2)[0];
        return rest.isEmpty() ? "/" : rest;
    }

    private static String trim(String path) {
        return path.length() > 1 && path.endsWith("/") ? trim(path.substring(0, path.length() - 1)) : path;
    }
}
