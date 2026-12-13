package io.effective.retrieval.core.runtime.context;

import java.util.List;
import java.util.Map;

/**
 * Feature 180 (FR-024/FR-025) — a bounded hop list connecting two packet resources. {@code confidenceMix}
 * counts the EXACT/INFERRED/HEURISTIC/MANUAL hops. {@code pathLength} ≤ the (tuned) ceiling; cycle-free.
 * No-path is an honest absence (empty/single-node), never a fabricated edge (FR-027).
 */
@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
public record RelationshipPath(
        String sourceId,
        String targetId,
        List<PathHop> path,
        String reason,
        int pathLength,
        @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = CompactValueSerializer.class)
        Map<String, Integer> confidenceMix
) {
    public RelationshipPath {
        path = List.copyOf(path == null ? List.of() : path);
        // Insertion-ordered copy preserving the canonical EXACT/INFERRED/HEURISTIC/MANUAL key order.
        java.util.LinkedHashMap<String, Integer> mix = new java.util.LinkedHashMap<>();
        if (confidenceMix != null) {
            mix.putAll(confidenceMix);
        }
        confidenceMix = java.util.Collections.unmodifiableMap(mix);
    }
}
