package com.releaseguard.core.testcase;

import java.util.List;

public record Content(String title, String objective, String testType, String priority, List<String> criterionIds,
                      List<String> preconditions, List<Step> steps, List<Step> expectedAssertions, List<String> questions) {
}
