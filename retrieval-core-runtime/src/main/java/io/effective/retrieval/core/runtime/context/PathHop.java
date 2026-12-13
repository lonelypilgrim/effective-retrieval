package io.effective.retrieval.core.runtime.context;

import java.util.List;

/**
 * Feature 180 (FR-025) — one hop of a {@link RelationshipPath}: a typed edge with its confidence and the
 * evidence refs (→ {@code evidencePacket[].id}) backing it. {@code linkType} is a 178 registry edge-type
 * name; {@code confidence} is {@code EXACT|INFERRED|HEURISTIC|MANUAL}.
 */
@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
public record PathHop(
        String sourceId,
        String linkType,
        String targetId,
        String confidence,
        List<String> evidenceRefs
) {
    public PathHop {
        evidenceRefs = List.copyOf(evidenceRefs == null ? List.of() : evidenceRefs);
    }
}
