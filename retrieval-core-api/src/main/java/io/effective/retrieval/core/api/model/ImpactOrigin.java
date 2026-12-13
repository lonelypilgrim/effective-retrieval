package io.effective.retrieval.core.api.model;

import java.util.List;

/**
 * Feature 531 (FR-007): one requested origin of a multi-origin or diff-seeded {@code impact}. {@code status} is
 * {@code RESOLVED}, {@code NOT_FOUND} or {@code AMBIGUOUS}; {@code resolvedId} and {@code location} are set only when
 * resolved. {@code reachedBy} lists the other origins whose contribution contains this one; {@code seededBy} (diff
 * mode only) lists at most {@link #SEEDED_BY_CAP} merged changed regions that seeded it, and {@code seededByTotal}
 * gives the full count only when that list was cut.
 */
public record ImpactOrigin(
        String requestedId,
        String status,
        String resolvedId,
        SourceLocation location,
        List<String> reachedBy,
        List<SeedRange> seededBy,
        Integer seededByTotal
) {
    public static final String RESOLVED = "RESOLVED";
    public static final String NOT_FOUND = "NOT_FOUND";
    public static final String AMBIGUOUS = "AMBIGUOUS";
    public static final int SEEDED_BY_CAP = 5;

    public ImpactOrigin {
        reachedBy = reachedBy == null || reachedBy.isEmpty() ? null : List.copyOf(reachedBy);
        seededBy = seededBy == null || seededBy.isEmpty() ? null : List.copyOf(seededBy);
    }
}
