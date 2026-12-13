package io.effective.retrieval.core.api.model.review;

import java.util.List;
import java.util.Objects;

/**
 * Feature 212 (RC1a): the resolver's verdict for one {@link ReviewTarget} (US3).
 *
 * <p>Exactly one of resolved / unresolved holds, keyed by {@link #resolution()}:
 * {@link Resolution#EXACT}/{@link Resolution#INFERRED} carry a non-null {@link #artifactId()};
 * {@link Resolution#AMBIGUOUS} carries the candidate list (capped at {@value #CANDIDATE_CAP}, with
 * {@link #candidatesOmitted()} / {@link #candidatesTotal()} when more existed) and a null
 * {@code artifactId} (never an auto-pick); {@link Resolution#UNRESOLVED} carries neither.
 *
 * @param input             the echoed input target
 * @param artifactId        resolved stable ID, or {@code null} when unresolved/ambiguous
 * @param resolution        the resolution verdict
 * @param candidates        candidate list (present for AMBIGUOUS; capped at {@value #CANDIDATE_CAP})
 * @param candidatesOmitted count of candidates omitted beyond the cap (0 when none)
 * @param candidatesTotal   total candidate count before capping
 */
public record ResolvedTarget(
        ReviewTarget input,
        String artifactId,
        Resolution resolution,
        List<Candidate> candidates,
        int candidatesOmitted,
        int candidatesTotal) {

    /** Maximum candidates listed for an ambiguous target (FR-018). */
    public static final int CANDIDATE_CAP = 10;

    public ResolvedTarget {
        input = Objects.requireNonNull(input, "input");
        resolution = Objects.requireNonNull(resolution, "resolution");
        candidates = List.copyOf(candidates == null ? List.of() : candidates);
    }

    /** Convenience: a resolved (EXACT/INFERRED) verdict with no candidate list. */
    public static ResolvedTarget resolved(ReviewTarget input, String artifactId, Resolution resolution) {
        return new ResolvedTarget(input, artifactId, resolution, List.of(), 0, 0);
    }

    /** Convenience: an UNRESOLVED (zero-hit) verdict. */
    public static ResolvedTarget unresolved(ReviewTarget input) {
        return new ResolvedTarget(input, null, Resolution.UNRESOLVED, List.of(), 0, 0);
    }
}
