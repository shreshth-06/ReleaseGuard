package com.releaseguard.core.investigation;

import java.util.UUID;

record Item(String id, String kind, String source, String text, UUID artifactId) {
}
