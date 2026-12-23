package com.releaseguard.core.ai;

import java.util.List;

public record InvestigationPromptInput(List<Evidence> evidence, List<String> problems) {

    public record Evidence(String id, String kind, String source, String text) {
    }
}
