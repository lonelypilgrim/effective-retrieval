package io.effective.retrieval.core.api.model.review;

import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;

/**
 * Feature 212 (RC1a): one incoming dependent in an {@link ImpactSection}. Because the underlying
 * {@code ImpactHop} carries no {@code file:line}, the {@code evidence} is filled by a per-hop
 * {@code snapshot.artifact(id)} lookup (RC-002).
 *
 * @param artifactId dependent stable ID
 * @param kind       dependent kind (namespaced)
 * @param hops       distance from the target (1-based)
 * @param evidence   {@code file:line} evidence
 */
public record ImpactRef(String artifactId, String kind, int hops, List<Evidence> evidence) {
    public ImpactRef {
        artifactId = artifactId == null ? "" : artifactId.trim();
        kind = kind == null ? "" : kind.trim();
        evidence = List.copyOf(evidence == null ? List.of() : evidence);
    }
}
