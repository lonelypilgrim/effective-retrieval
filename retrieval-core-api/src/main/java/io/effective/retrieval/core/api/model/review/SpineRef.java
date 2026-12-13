package io.effective.retrieval.core.api.model.review;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;

/**
 * Feature 212 (RC1a): a framework-entrypoint ("spine") context reference in a
 * {@link NeighborhoodSection}. Bounded and may be empty.
 *
 * @param artifactId entrypoint stable ID
 * @param kind       entrypoint kind (namespaced)
 * @param name       entrypoint name
 * @param confidence the edge confidence
 * @param evidence   {@code file:line} evidence
 */
public record SpineRef(
        String artifactId,
        String kind,
        String name,
        Confidence confidence,
        List<Evidence> evidence) {
    public SpineRef {
        artifactId = artifactId == null ? "" : artifactId.trim();
        kind = kind == null ? "" : kind.trim();
        name = name == null ? "" : name.trim();
        confidence = confidence == null ? Confidence.HEURISTIC : confidence;
        evidence = List.copyOf(evidence == null ? List.of() : evidence);
    }
}
