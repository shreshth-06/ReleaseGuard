package com.releaseguard.core.environment;

import com.releaseguard.core.common.Checks;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

@Component
public class TargetPolicy {

    private static final Pattern HOST = Pattern.compile("[a-z0-9]([a-z0-9.-]*[a-z0-9])?");
    private static final Pattern PATH = Pattern.compile("/[A-Za-z0-9/_.~-]{0,499}");
    private static final Pattern NUMERIC_HOST = Pattern.compile("(.*\\.)?(0x[0-9a-f]*|[0-9]+)");

    private final Set<String> allowed = new LinkedHashSet<>();

    TargetPolicy(@Value("${releaseguard.allowed-targets}") String list, Environment spring) {
        boolean local = spring.acceptsProfiles(Profiles.of("local"));
        Arrays.stream(list.split(",")).map(String::strip).filter(s -> !s.isEmpty()).forEach(entry -> {
            String origin = origin(new Checks(), entry);
            String host = origin == null ? "" : URI.create(origin).getHost();
            boolean internal = host.equals("localhost") || host.matches(".*\\.(localhost|local|internal)");
            if (origin == null || internal || !local && !host.contains(".")) {
                throw new IllegalStateException("ALLOWED_TARGETS has an entry that can never be a safe target: " + entry);
            }
            allowed.add(origin);
        });
    }

    public Set<String> allowed() {
        return Set.copyOf(allowed);
    }

    String check(Checks checks, String value) {
        String origin = origin(checks, value);
        if (origin != null && !allowed.contains(origin)) {
            checks.reject("baseUrl", "TARGET_NOT_ALLOWED", allowed.isEmpty()
                    ? "No test targets are approved for this installation."
                    : "This address is not approved for testing. Approved: " + String.join(", ", allowed) + ".");
            return null;
        }
        return origin;
    }

    private static String origin(Checks checks, String value) {
        String text = checks.line("baseUrl", value, 1, 300);
        if (text.isEmpty()) {
            return null;
        }
        URI uri;
        try {
            uri = new URI(text);
        } catch (URISyntaxException e) {
            return invalid(checks);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            checks.reject("baseUrl", "SCHEME_NOT_ALLOWED", "Use an address that starts with http:// or https://.");
            return null;
        }
        if (uri.getRawUserInfo() != null || uri.getRawAuthority() != null && uri.getRawAuthority().contains("@")) {
            checks.reject("baseUrl", "CREDENTIALS_IN_URL", "Remove the user name or password from the address.");
            return null;
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null || !Set.of("", "/").contains(uri.getRawPath())) {
            checks.reject("baseUrl", "PATH_NOT_ALLOWED", "Give only the address, such as http://buggyshop:3001. Paths go in the allowed routes.");
            return null;
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        int port = uri.getPort();
        if (!HOST.matcher(host).matches() || host.contains("..") || port == 0 || port > 65535) {
            return invalid(checks);
        }
        if (NUMERIC_HOST.matcher(host).matches()) {
            checks.reject("baseUrl", "IP_NOT_ALLOWED", "Use a host name, not an IP address.");
            return null;
        }
        boolean usual = port == -1 || port == (scheme.equals("http") ? 80 : 443);
        return scheme + "://" + host + (usual ? "" : ":" + port);
    }

    private static String invalid(Checks checks) {
        checks.reject("baseUrl", "URL_INVALID", "Enter a full address, such as http://buggyshop:3001.");
        return null;
    }

    static List<String> prefixes(Checks checks, List<String> values) {
        Set<String> prefixes = new LinkedHashSet<>();
        if (values == null || values.isEmpty()) {
            checks.reject("allowedRoutePrefixes", "REQUIRED", "Add at least one route, such as /products.");
            return List.of();
        }
        if (values.size() > 20) {
            checks.reject("allowedRoutePrefixes", "TOO_MANY", "Use at most 20 routes.");
            return List.of();
        }
        for (int i = 0; i < values.size(); i++) {
            String prefix = path(checks, "allowedRoutePrefixes[" + i + "]", values.get(i));
            prefixes.add(prefix);
        }
        return List.copyOf(prefixes);
    }

    static String healthPath(Checks checks, String value) {
        return value == null || value.isBlank() ? null : path(checks, "healthCheckPath", value);
    }

    private static String path(Checks checks, String field, String value) {
        String path = checks.line(field, value, 1, 500);
        boolean dots = Arrays.stream(path.split("/")).anyMatch(part -> part.equals(".") || part.contains(".."));
        if (!path.isEmpty() && (!PATH.matcher(path).matches() || path.contains("//") || dots)) {
            checks.reject(field, "PATH_INVALID", "Start with / and use letters, numbers, /, -, _, . and ~ only.");
        }
        return path;
    }
}
