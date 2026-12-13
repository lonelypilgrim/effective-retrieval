package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.SourceLocation;
import java.util.List;
import java.util.Map;

/**
 * Feature 292 — one resolve_symbol candidate hit from {@link LuceneArtifactSearch#resolveSymbolCandidates}.
 */
public record ResolveCandidate(
        String id,
        String name,
        String qualifiedName,
        String kind,
        String sourceLocation,
        SourceLocation location,
        Confidence confidence,
        Map<String, List<String>> attrValues,
        ResolveMatchStrength matchStrength
) {
    public ResolveCandidate {
        attrValues = Map.copyOf(attrValues == null ? Map.of() : attrValues);
    }
}
