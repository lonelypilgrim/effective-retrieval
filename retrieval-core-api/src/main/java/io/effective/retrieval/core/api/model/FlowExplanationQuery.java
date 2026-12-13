package io.effective.retrieval.core.api.model;

import java.util.Set;
import java.util.TreeSet;

public record FlowExplanationQuery(
        String entryArtifactId,
        RetrievalControls controls,
        Set<String> allowedArtifactKinds,
        String cursor
) {
    public FlowExplanationQuery {
        entryArtifactId = entryArtifactId == null ? null : entryArtifactId.trim();
        controls = controls == null ? RetrievalControls.defaults() : controls;
        allowedArtifactKinds = normalizeKinds(allowedArtifactKinds);
        cursor = cursor == null || cursor.isBlank() ? null : cursor.trim();
    }

    public FlowExplanationQuery(String entryArtifactId) {
        this(entryArtifactId, RetrievalControls.defaults(), Set.of(), null);
    }

    public FlowExplanationQuery(String entryArtifactId, RetrievalControls controls, String cursor) {
        this(entryArtifactId, controls, Set.of(), cursor);
    }

    private static Set<String> normalizeKinds(Set<String> values) {
        if (values == null || values.isEmpty()) {
            return Set.of();
        }
        TreeSet<String> normalized = new TreeSet<>();
        for (String value : values) {
            if (value == null || value.isBlank()) {
                continue;
            }
            normalized.add(NamespacedName.requireValid(value.trim(), "artifact kind"));
        }
        return Set.copyOf(normalized);
    }
}
