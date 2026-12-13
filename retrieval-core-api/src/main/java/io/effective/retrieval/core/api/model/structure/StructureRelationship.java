package io.effective.retrieval.core.api.model.structure;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;

/**
 * One adjacent link grouped into the relationships block. {@code neighborKind}/
 * {@code neighborName} may be null when the neighbor id does not resolve in the
 * snapshot (recorded rather than dropped). {@code evidence} is the link's
 * evidence when available.
 */
public record StructureRelationship(
        Direction direction,
        String type,
        String neighborId,
        String neighborKind,
        String neighborName,
        Confidence confidence,
        String reason,
        Evidence evidence
) {
    public StructureRelationship {
        if (direction == null) {
            throw new IllegalArgumentException("StructureRelationship.direction is required");
        }
        if (type == null || type.isBlank()) {
            throw new IllegalArgumentException("StructureRelationship.type is required");
        }
        if (neighborId == null || neighborId.isBlank()) {
            throw new IllegalArgumentException("StructureRelationship.neighborId is required");
        }
    }
}
