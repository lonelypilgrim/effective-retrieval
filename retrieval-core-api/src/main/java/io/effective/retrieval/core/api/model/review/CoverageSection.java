package io.effective.retrieval.core.api.model.review;

import java.util.List;

/**
 * Feature 212 (RC1a): a projection of the feature-207 {@code TestCoverageView} for a review target.
 *
 * <p>Feature 334 added {@link #callEvidenceCount()} / {@link #namingOnlyCount()}. Both come from the coverage
 * view's PUBLISHED split — the same source {@link #coverageGap()} already reads — and never from the length
 * of {@link #coveringTests()}. They therefore survive the per-section cap and the total item budget: a
 * section trimmed to an empty list still reports the subject's coverage split, exactly as the gap indicator
 * still reports {@code true}. Deriving them from the retained list would let a trimmed packet claim "no
 * coverage of any kind" about an artifact with a dozen name matches, while {@code coverageGap} said
 * otherwise on the same object.
 *
 * <p><b>Bound.</b> The split is counted over the coverage view's own BOUNDED entry set (that view caps its
 * entries), so on a subject with more covering entries than the cap these are lower bounds, not exhaustive
 * totals — {@code get_test_coverage} owns the complete answer and reports its own truncation. This is a
 * weaker claim than "the subject's total coverage" and is deliberately stated as such.
 *
 * @param status            the coverage status (from {@code TestCoverageView})
 * @param direction         {@code covered_by} for production targets
 * @param coveringTests     member-union covering tests (bounded; RC1a), call-evidence entries ordered first
 * @param uncoveredCallees  <strong>[RC1b/213]</strong> net-new derivation; EMPTY in RC1a
 * @param callEvidenceCount covering tests that REACH the subject (view split, not list length — 334)
 * @param namingOnlyCount   covering tests that only match by name (view split, not list length — 334)
 * @param coverageGap       true when no call-evidence covering tests exist
 * @param truncated         true when covering tests were omitted by the cap
 * @param omittedCount      exact count of omitted covering tests
 * @param followupHandle    → {@code get_test_coverage}; empty when none
 */
public record CoverageSection(
        String status,
        String direction,
        List<CoverageRef> coveringTests,
        List<CalleeRef> uncoveredCallees,
        int callEvidenceCount,
        int namingOnlyCount,
        boolean coverageGap,
        boolean truncated,
        int omittedCount,
        String followupHandle) {
    public CoverageSection {
        status = status == null ? "" : status.trim();
        direction = direction == null ? "" : direction.trim();
        coveringTests = List.copyOf(coveringTests == null ? List.of() : coveringTests);
        uncoveredCallees = List.copyOf(uncoveredCallees == null ? List.of() : uncoveredCallees);
        callEvidenceCount = Math.max(0, callEvidenceCount);
        namingOnlyCount = Math.max(0, namingOnlyCount);
        followupHandle = followupHandle == null ? "" : followupHandle.trim();
    }
}
