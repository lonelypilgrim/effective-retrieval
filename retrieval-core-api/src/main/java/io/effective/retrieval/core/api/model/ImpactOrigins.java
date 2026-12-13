package io.effective.retrieval.core.api.model;

import java.util.List;

/**
 * Feature 531 (FR-003, FR-007, FR-015): the origin set of a multi-origin or diff-seeded {@code impact} reply. Every
 * such reply carries it, refusals included ({@code entries} may be empty); {@code diff} is set only when a diff ran.
 */
public record ImpactOrigins(int originCap, List<ImpactOrigin> entries, DiffSummary diff) {
    /** Feature 531 (FR-003): the most distinct origins one request may carry. */
    public static final int ORIGIN_CAP = 50;

    public ImpactOrigins {
        entries = entries == null ? List.of() : List.copyOf(entries);
    }
}
