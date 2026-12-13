package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.SourceLocation;
import java.util.List;
import java.util.Map;

/**
 * Feature 272 — one structural-search hit, returned by
 * {@link LuceneArtifactSearch#structuralSearch}. Carries the artifact identity + evidence the service
 * needs to build a {@code RankedResult}, PLUS the stored {@code attr.<key>} values map so the service
 * can compute the per-result {@code matchedAttributes} disclosure (FR-024) WITHOUT re-reading the
 * index. Rank/score are assigned by the service after deterministic ordering (the index returns an
 * unranked set).
 *
 * @param id           the stable artifact id
 * @param name         the artifact name
 * @param qualifiedName the artifact qualified name (may be blank, e.g. some {@code config.property})
 * @param kind         the artifact kind
 * @param sourceLocation the {@code path:Lline} evidence string
 * @param location     the structured {@link SourceLocation}
 * @param confidence   the stored artifact confidence band
 * @param attrValues   {@code attribute -> stored values} (the {@code attr.} prefix stripped), for the
 *                     {@code matchedAttributes} computation
 */
public record StructuralHit(
        String id,
        String name,
        String qualifiedName,
        String kind,
        String sourceLocation,
        SourceLocation location,
        Confidence confidence,
        Map<String, List<String>> attrValues
) {
    public StructuralHit {
        attrValues = Map.copyOf(attrValues == null ? Map.of() : attrValues);
    }
}
