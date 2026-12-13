package io.effective.retrieval.core.runtime.context;

import java.util.List;

/**
 * Feature 180 (FR-040) — a scored, evidence-backed artifact. {@code score} is the integer-bp total (FR-020).
 * {@code scoreBand} ∈ {@code primary|secondary|peripheral}. {@code whyRelated} has ≥1 entry always (FR-023).
 * {@code changeSurface} is the embedded fix-context WIRE projection ({@code AssembleFixContextTool.toPayload}
 * = {@code ChangePacketWire.toWire}) — present ONLY for method+modify (FR-043); the packer MUST NOT mutate it.
 */
@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
public record RankedResource(
        int rank,
        String artifactId,
        String kind,
        String name,
        String qualifiedName,
        String module,
        String producer,
        long score,
        String scoreBand,
        String role,
        List<String> whyRelated,
        List<RankFeature> rankEvidence,
        List<String> evidenceRefs,
        List<FollowUpHint> followUpHandles,
        @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = CompactValueSerializer.class)
        Object changeSurface
) {
    public RankedResource {
        whyRelated = List.copyOf(whyRelated == null ? List.of() : whyRelated);
        rankEvidence = rankEvidence == null ? null : List.copyOf(rankEvidence);
        evidenceRefs = List.copyOf(evidenceRefs == null ? List.of() : evidenceRefs);
        followUpHandles = List.copyOf(followUpHandles == null ? List.of() : followUpHandles);
    }

    public RankedResource withRank(int newRank) {
        return new RankedResource(newRank, artifactId, kind, name, qualifiedName, module, producer, score,
                scoreBand, role, whyRelated, rankEvidence, evidenceRefs, followUpHandles, changeSurface);
    }
}
