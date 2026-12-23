package com.releaseguard.core.ai;

import java.util.List;

public record GenerationPromptInput(String requirementTitle, String requirementText, List<Criterion> criteria,
                                    List<String> focus, int minimumTests, int maximumTests, String guidance,
                                    List<String> pages, List<String> dataReferences, List<Element> elements,
                                    List<String> problems) {

    public record Criterion(String id, String text) {
    }

    public record Element(String key, String page, String state, String role, String name, String text) {
    }
}
