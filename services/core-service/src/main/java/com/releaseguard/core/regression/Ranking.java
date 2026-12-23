package com.releaseguard.core.regression;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

final class Ranking {

    enum SourceType { BUG, REQUIREMENT, TEST_CASE }

    enum Code { LINKED_TEST, SOURCE_TEST, CRITERION_CHANGED, FAILED_FIX_CHECK, SAME_CRITERION, SAME_REQUIREMENT, SHARED_TAG, SAME_INCIDENT }

    record Ref(UUID id, String displayKey) {
    }

    record Reason(Code code, String text) {
    }

    record Remark(String code, String message) {
    }

    record LastResult(UUID resultId, UUID runId, String runKey, String status, String buildLabel, Instant at) {
    }

    record Stability(int passed, int failed, int other) {
    }

    record Source(SourceType type, UUID id, String displayKey, String title, String status, UUID projectId, UUID testCaseId, Ref requirement, int currentRevision, Map<String, String> criteria,
                  Set<String> covered, Set<String> tags, UUID incident, UUID environmentId) {
    }

    record Candidate(UUID testCaseId, UUID versionId, String displayKey, String title, int versionNumber, int newestVersion, String priority, String testType, String status, boolean approved,
                     UUID environmentId, String environmentName, Ref requirement, Integer revision, int currentRevision, Map<String, String> criteria, Set<String> tags, String incidentRun, String fixRun,
                     LastResult lastResult, Stability stability, boolean unstable) {
    }

    record Recommendation(UUID testCaseId, UUID versionId, String displayKey, String title, int versionNumber, String priority, String testType, Ref requirement, List<Reason> reasons, boolean suggested,
                          Remark blocked, List<Remark> warnings, LastResult lastResult, Stability stability) {
    }

    record Ranked(List<Recommendation> items, int unrelatedApproved) {
    }

    private static final List<String> PRIORITIES = List.of("CRITICAL", "HIGH", "MEDIUM", "LOW");

    private Ranking() {
    }

    static Ranked rank(Source source, List<Candidate> candidates, UUID environment) {
        List<Recommendation> items = new ArrayList<>();
        int unrelated = 0;
        for (Candidate c : candidates) {
            boolean own = c.testCaseId().equals(source.testCaseId());
            if (!own && (c.status().equals("ARCHIVED") || c.status().equals("REJECTED") && !c.approved())) {
                continue;
            }
            List<Reason> reasons = reasons(source, c, own);
            if (reasons.isEmpty()) {
                unrelated += c.approved() ? 1 : 0;
                continue;
            }
            Remark blocked = blocked(c, environment);
            Code best = reasons.getFirst().code();
            boolean close = best.compareTo(source.type() == SourceType.REQUIREMENT ? Code.SAME_REQUIREMENT : Code.SAME_CRITERION) <= 0;
            items.add(new Recommendation(c.testCaseId(), c.versionId(), c.displayKey(), c.title(), c.versionNumber(), c.priority(), c.testType(), c.requirement(), reasons, close && blocked == null, blocked,
                    warnings(c), c.lastResult(), c.stability()));
        }
        items.sort(Comparator.comparing((Recommendation r) -> r.reasons().getFirst().code()).thenComparing(r -> PRIORITIES.indexOf(r.priority())).thenComparing(Recommendation::displayKey));
        return new Ranked(items, unrelated);
    }

    private static List<Reason> reasons(Source s, Candidate c, boolean own) {
        List<Reason> found = new ArrayList<>();
        if (own) {
            found.add(s.type() == SourceType.BUG ? new Reason(Code.LINKED_TEST, "It is the test linked to " + s.displayKey() + ".") : new Reason(Code.SOURCE_TEST, "It is the test you chose."));
        }
        boolean sameRequirement = s.requirement() != null && c.requirement() != null && s.requirement().id().equals(c.requirement().id());
        if (sameRequirement && s.type() == SourceType.REQUIREMENT) {
            var changed = new TreeSet<String>();
            c.criteria().forEach((key, text) -> {
                if (!text.equals(s.criteria().get(key))) {
                    changed.add(key + (s.criteria().containsKey(key) ? "" : " (removed)"));
                }
            });
            if (!changed.isEmpty()) {
                found.add(new Reason(Code.CRITERION_CHANGED, "It checks " + String.join(", ", changed) + ", which changed after revision " + c.revision() + "."));
            }
        }
        if (c.fixRun() != null) {
            found.add(new Reason(Code.FAILED_FIX_CHECK, "It failed in " + c.fixRun() + ", an earlier check of this bug."));
        }
        if (sameRequirement) {
            var shared = new TreeSet<>(c.criteria().keySet());
            shared.retainAll(s.covered());
            if (!own && s.type() != SourceType.REQUIREMENT && !shared.isEmpty()) {
                found.add(new Reason(Code.SAME_CRITERION, "It checks the same criterion of " + s.requirement().displayKey() + ": " + String.join(", ", shared) + "."));
            } else if (!own) {
                found.add(new Reason(Code.SAME_REQUIREMENT, "It belongs to the same requirement, " + s.requirement().displayKey() + "."));
            }
        } else {
            var tags = new TreeSet<>(c.tags());
            tags.retainAll(s.tags());
            if (!own && !tags.isEmpty()) {
                found.add(new Reason(Code.SHARED_TAG, "Its requirement " + c.requirement().displayKey() + " has the same tag: " + String.join(", ", tags) + "."));
            }
        }
        if (!own && c.incidentRun() != null) {
            found.add(new Reason(Code.SAME_INCIDENT, "It failed in the same run, " + c.incidentRun() + "."));
        }
        return found;
    }

    private static Remark blocked(Candidate c, UUID environment) {
        if (c.status().equals("ARCHIVED")) {
            return new Remark("ARCHIVED", "This test is archived.");
        }
        if (!c.approved()) {
            return new Remark("NOT_APPROVED", "No version of this test is approved yet.");
        }
        return c.environmentId().equals(environment) ? null : new Remark("WRONG_ENVIRONMENT", "This test was written for " + name(c.environmentName()) + ".");
    }

    private static String name(String environment) {
        return environment.equals("QA") ? "QA" : environment.charAt(0) + environment.substring(1).toLowerCase(Locale.ROOT);
    }

    private static List<Remark> warnings(Candidate c) {
        List<Remark> found = new ArrayList<>();
        if (c.revision() != null && c.revision() < c.currentRevision()) {
            found.add(new Remark("OLDER_REVISION", "Written for revision " + c.revision() + " of " + c.requirement().displayKey() + ", which is now at revision " + c.currentRevision() + ". Check that it still fits."));
        }
        if (c.approved() && c.newestVersion() > c.versionNumber()) {
            found.add(new Remark("NEWER_DRAFT", "Version " + c.newestVersion() + " is not approved. Version " + c.versionNumber() + " would run."));
        }
        if (c.unstable()) {
            found.add(new Remark("UNSTABLE", "It recently passed and failed on the same build, or passed only on a retry."));
        }
        return found;
    }
}
