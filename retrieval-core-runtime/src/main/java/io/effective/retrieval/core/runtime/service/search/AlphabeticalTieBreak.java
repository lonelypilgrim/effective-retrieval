package io.effective.retrieval.core.runtime.service.search;

/**
 * Feature 311: feature 280's original order — {@code score desc → artifactId asc} — preserved as a
 * selectable rule rather than deleted.
 *
 * <p>It exists for two reasons that are really one deliverable:
 *
 * <ul>
 *   <li><b>The A/B control arm.</b> A ranking change owes a depth-complete verdict (feature 308), and
 *       that needs a control that is byte-identical to the shipped build <i>by construction</i> —
 *       otherwise the instrument cannot separate "this change did nothing" from "the harness moved".
 *       This rule reproduces 280's selection exactly, so the control pair cannot drift.</li>
 *   <li><b>The operator escape hatch.</b> An operator who finds coupling ordering wrong for their
 *       corpus gets today's behaviour back by name, not by reverting a release.</li>
 * </ul>
 *
 * <p>Note it ignores {@link TieBreakCandidate#couplingDegree()} entirely. That is the point: this is
 * the pre-311 order, and reading the new signal here — even "harmlessly" — would break FR-009's
 * ranked-row identity and silently invalidate every control arm measured against it.
 */
public final class AlphabeticalTieBreak implements TieBreakRule {

    /** The registry key. Pinned by FR-008 so the surfaces, the diagnostic and the goldens agree. */
    public static final String NAME = "alphabetical";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public int compare(TieBreakCandidate a, TieBreakCandidate b) {
        int byScore = Double.compare(b.score(), a.score()); // score DESC
        if (byScore != 0) {
            return byScore;
        }
        return a.artifactId().compareTo(b.artifactId()); // T4: identifier ASC, and T1's totality
    }

    @Override
    public String toString() {
        return NAME;
    }
}
