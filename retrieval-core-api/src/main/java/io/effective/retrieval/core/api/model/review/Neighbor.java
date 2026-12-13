package io.effective.retrieval.core.api.model.review;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;

/**
 * Feature 212 (RC1a): one caller or callee in a {@link NeighborList} (reuses the fix-context neighbor
 * shape). Each neighbor carries {@code file:line} evidence and a confidence label (RC-002).
 *
 * @param artifactId neighbor stable ID
 * @param kind       neighbor kind (namespaced)
 * @param name       neighbor name
 * @param confidence the call-edge confidence
 * @param evidence   {@code file:line} evidence for the relationship
 */
public record Neighbor(
        String artifactId,
        String kind,
        String name,
        Confidence confidence,
        List<Evidence> evidence) {
    public Neighbor {
        artifactId = artifactId == null ? "" : artifactId.trim();
        kind = kind == null ? "" : kind.trim();
        name = name == null ? "" : name.trim();
        confidence = confidence == null ? Confidence.HEURISTIC : confidence;
        evidence = List.copyOf(evidence == null ? List.of() : evidence);
    }
}
