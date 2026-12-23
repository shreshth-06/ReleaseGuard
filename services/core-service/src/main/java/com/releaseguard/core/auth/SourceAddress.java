package com.releaseguard.core.auth;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class SourceAddress {

    private static final Pattern IPV4 = Pattern.compile("(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}");
    private static final Pattern IPV6 = Pattern.compile("(?=.*:)[0-9a-fA-F:.]{2,45}");
    private final List<String> proxies;

    SourceAddress(@Value("${releaseguard.trusted-proxies}") String proxies) {
        this.proxies = Arrays.stream(proxies.split(",")).map(String::strip).filter(p -> !p.isEmpty()).toList();
    }

    String of(HttpServletRequest request) {
        String peer = request.getRemoteAddr();
        List<String> forwarded = java.util.Collections.list(request.getHeaders("X-Forwarded-For"));
        if (forwarded.size() != 1 || !isProxy(peer)) {
            return peer;
        }
        String given = forwarded.getFirst().strip();
        if (!IPV4.matcher(given).matches() && !IPV6.matcher(given).matches()) {
            return peer;
        }
        try {
            return InetAddress.getByName(given).getHostAddress();
        } catch (UnknownHostException e) {
            return peer;
        }
    }

    private boolean isProxy(String peer) {
        for (String proxy : proxies) {
            try {
                InetAddress address = InetAddress.getByName(peer);
                if (Arrays.asList(InetAddress.getAllByName(proxy)).contains(address)) {
                    return true;
                }
            } catch (UnknownHostException e) {
                // Shreshth :: Not running, so it cannot be the caller.
            }
        }
        return false;
    }
}
