package com.releaseguard.core.discovery;

import java.util.Map;

public record DiscoveredElement(String key, String route, String stateKey, String role, String name, String text,
                                Map<String, Object> locator, boolean verified) {
}
