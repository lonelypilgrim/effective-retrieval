package io.effective.retrieval.core.runtime.service.resolve;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.api.model.structural.MatchedAttribute;
import java.util.List;

/**
 * Feature 292 (FR-010) — the ONE authoritative resolution row (no {@code score}).
 *
 * <p>Feature 505: {@code location} is the artifact's stored coordinate, the same one search rows
 * carry. It is null for a row built without one (the eight-argument constructor, or a caller passing
 * null), and the served row then omits the key. The service never builds one: {@code toRef} maps a
 * missing candidate location to UNKNOWN/NONE.
 */
public record ResolvedRef(
        String artifactId,
        String kind,
        String name,
        String qualifiedName,
        Confidence confidence,
        List<MatchedAttribute> matchedAttributes,
        String sourceLocation,
        SourceLocation location,
        int rank
) {
    public ResolvedRef {
        matchedAttributes = List.copyOf(matchedAttributes == null ? List.of() : matchedAttributes);
    }

    /** A row with no stored coordinate (pre-505 shape). */
    public ResolvedRef(String artifactId, String kind, String name, String qualifiedName, Confidence confidence,
            List<MatchedAttribute> matchedAttributes, String sourceLocation, int rank) {
        this(artifactId, kind, name, qualifiedName, confidence, matchedAttributes, sourceLocation, null, rank);
    }
}
