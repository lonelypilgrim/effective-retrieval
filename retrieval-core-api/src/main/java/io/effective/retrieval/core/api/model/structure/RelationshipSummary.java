package io.effective.retrieval.core.api.model.structure;

import java.util.List;

/**
 * Feature 230 — the additive ORIENTATION aggregate over the FULL pre-truncation relationship set of a
 * {@code describe_artifact_structure} response. Computed over BOTH directions summed, BEFORE the per-direction
 * emit caps and the byte-ceiling trim, then attached LATE via
 * {@link ArtifactStructure#withRelationshipSummary(RelationshipSummary)}. Present only when the relationship
 * set is non-empty (absent on empty for additive parity, FR-008).
 *
 * <p>The nested kind/count record is deliberately {@code RelationshipSummary.KindCount} to AVOID the two
 * pre-existing {@code KindCount} types ({@code core/api/model/KindCount} and
 * {@code core/api/model/cluster/KindCount}).
 *
 * @param total  the exact full pre-truncation relationship count (both directions, FR-009)
 * @param byKind per relationship {@code type} count, ordered count-DESC then kind-ASC (FR-010)
 */
public record RelationshipSummary(int total, List<KindCount> byKind) {

    public RelationshipSummary {
        byKind = byKind == null ? List.of() : List.copyOf(byKind);
    }

    /** Feature 230 — one relationship-kind bucket (kind == {@link StructureRelationship#type()}). */
    public record KindCount(String kind, int count) {
    }
}
