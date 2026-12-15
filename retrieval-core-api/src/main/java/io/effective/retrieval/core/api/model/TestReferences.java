package io.effective.retrieval.core.api.model;

import java.util.List;

/** Class-only evidence. The owner ID authenticates discovery and is never a run recommendation. */
public record TestReferences(List<Item> items, boolean partial) {
    public TestReferences {
        items = List.copyOf(items);
    }

    public TestReferences prefix(int count) {
        return count == items.size() ? this : new TestReferences(items.subList(0,count),true);
    }

    public String caveat() {
        return "Class references prove neither invocation nor execution. Missing references are inconclusive.";
    }

    public record Item(String subjectId, String testClassId, String testClass, String sourceId, String linkId,
                       String ownerId, String sourcePath, int lineStart, int lineEnd, EvidencePrecision precision,
                       String producer, String reason, Confidence confidence) {}
}
