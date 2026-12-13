package io.effective.retrieval.core.api.model.review;

import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;

/**
 * Feature 212: one uncovered callee in a {@link CoverageSection#uncoveredCallees()}.
 *
 * <p><strong>[RC1b/213]</strong> — the {@code uncoveredCallees} derivation is net-new and is filled by
 * RC1b. The field/record exist now (additive) but stay empty in RC1a.
 *
 * @param artifactId callee stable ID
 * @param kind       callee kind (namespaced)
 * @param evidence   {@code file:line} evidence
 */
public record CalleeRef(String artifactId, String kind, List<Evidence> evidence) {
    public CalleeRef {
        artifactId = artifactId == null ? "" : artifactId.trim();
        kind = kind == null ? "" : kind.trim();
        evidence = List.copyOf(evidence == null ? List.of() : evidence);
    }
}
