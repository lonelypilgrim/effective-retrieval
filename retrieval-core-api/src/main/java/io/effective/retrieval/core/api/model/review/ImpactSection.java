package io.effective.retrieval.core.api.model.review;

import java.util.List;

/**
 * Feature 212 (RC1a): the reverse-impact radius of a {@link TargetReview} — the incoming dependents,
 * bounded with honest truncation metadata.
 *
 * @param reverseImpact  incoming dependents (bounded)
 * @param truncated      true when refs were omitted by the cap
 * @param omittedCount   exact count of omitted refs
 * @param followupHandle e.g. {@code impact@after=<lastId>} → {@code impact} tool; empty when none
 */
public record ImpactSection(
        List<ImpactRef> reverseImpact,
        boolean truncated,
        int omittedCount,
        String followupHandle) {
    public ImpactSection {
        reverseImpact = List.copyOf(reverseImpact == null ? List.of() : reverseImpact);
        followupHandle = followupHandle == null ? "" : followupHandle.trim();
    }
}
