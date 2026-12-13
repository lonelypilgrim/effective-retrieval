package io.effective.retrieval.core.api.model.structure;

import java.util.Map;

/**
 * A deterministic re-query handle (Feature 058) — no server-side cursor state.
 * {@code kind} ∈ {{@code CONTINUE_SECTION}, {@code EXPAND_RELATIONSHIPS},
 * {@code FETCH_NEIGHBOR}}; {@code params} carries the re-query parameters.
 */
public record StructureFollowup(
        String kind,
        Map<String, Object> params
) {
    public StructureFollowup {
        if (kind == null || kind.isBlank()) {
            throw new IllegalArgumentException("StructureFollowup.kind is required");
        }
        params = params == null ? Map.of() : Map.copyOf(params);
    }
}
