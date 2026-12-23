package com.releaseguard.worker.browser;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class TargetGuard {

    public record Target(String origin, String hostAndPort, int port, InetAddress address) {

        String resolverRules() {
            String ip = address.getHostAddress();
            return "MAP " + hostAndPort + " " + (ip.contains(":") ? "[" + ip + "]" : ip) + ":" + port + ",MAP * ~NOTFOUND";
        }
    }

    public interface Resolver {
        InetAddress[] lookUp(String host) throws UnknownHostException;
    }

    private final Set<String> allowed;
    private final Set<String> internalHosts;
    private final Resolver resolver;

    @Autowired
    TargetGuard(@Value("${releaseguard.allowed-targets}") String allowed,
                @Value("${releaseguard.internal-target-hosts}") String internalHosts) {
        this(allowed, internalHosts, InetAddress::getAllByName);
    }

    public TargetGuard(String allowed, String internalHosts, Resolver resolver) {
        this.allowed = list(allowed);
        this.internalHosts = list(internalHosts);
        this.resolver = resolver;
    }

    private static Set<String> list(String text) {
        return Arrays.stream(text.split(",")).map(String::strip).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
    }

    public Target check(String origin) {
        if (!allowed.contains(origin)) {
            throw new Refused("TARGET_NOT_ALLOWED");
        }
        URI uri = URI.create(origin);
        String host = uri.getHost();
        if (host == null || uri.getRawUserInfo() != null || host.matches("(.*\\.)?(0x[0-9a-f]*|[0-9]+)") || host.startsWith("[")) {
            throw new Refused("TARGET_NOT_ALLOWED");
        }
        InetAddress[] addresses;
        try {
            addresses = resolver.lookUp(host);
        } catch (UnknownHostException e) {
            throw new Refused("HOST_NOT_FOUND");
        }
        if (addresses.length == 0 || !Arrays.stream(addresses).allMatch(a -> permitted(a, internalHosts.contains(host)))) {
            throw new Refused("ADDRESS_NOT_ALLOWED");
        }
        int port = uri.getPort() != -1 ? uri.getPort() : uri.getScheme().equals("https") ? 443 : 80;
        return new Target(origin, host + ":" + port, port, addresses[0]);
    }

    static boolean permitted(InetAddress a, boolean internal) {
        if (a.isLoopbackAddress() || a.isAnyLocalAddress() || a.isLinkLocalAddress() || a.isMulticastAddress()) {
            return false;
        }
        byte[] b = a.getAddress();
        int first = b[0] & 0xff;
        int second = b[1] & 0xff;
        boolean isPrivate;
        if (b.length == 4) {
            boolean reserved = first == 0 || first >= 240 || first == 198 && (second == 18 || second == 19)
                    || first == 192 && second == 0 && (b[2] == 0 || b[2] == 2)
                    || first == 198 && second == 51 && b[2] == 100 || first == 203 && second == 0 && b[2] == 113;
            if (reserved) {
                return false;
            }
            isPrivate = a.isSiteLocalAddress() || first == 100 && second >= 64 && second < 128;
        } else {
            boolean tunnel = first == 0x20 && second == 0x02 || first == 0x20 && second == 0x01 && b[2] == 0 && b[3] == 0;
            isPrivate = (first & 0xfe) == 0xfc;
            if (!isPrivate && ((first & 0xe0) != 0x20 || tunnel)) {
                return false;
            }
        }
        return internal || !isPrivate;
    }
}
