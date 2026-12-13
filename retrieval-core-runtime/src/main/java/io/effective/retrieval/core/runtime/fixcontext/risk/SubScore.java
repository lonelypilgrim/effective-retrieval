package io.effective.retrieval.core.runtime.fixcontext.risk;

import java.util.List;

/**
 * Feature 153 — one of the four DISJOINT change-risk sub-scores
 * ({@code testGap}/{@code blastRadius}/{@code dataRisk}/{@code uncertainty}).
 *
 * @param name            the axis name (one of {@link ChangeRiskCodes#AXIS_ORDER})
 * @param score           an integer 0..100 (basis-points scale; FR-005a curves)
 * @param band            {@code low}/{@code medium}/{@code high} (integer thresholds, FR-008)
 * @param reasons         CLOSED reason codes that fired (deterministic order; {@link ChangeRiskCodes#REASON_CODES})
 * @param missingEvidence CLOSED honesty list of absent signals ({@link ChangeRiskCodes#MISSING_EVIDENCE_CODES})
 */
public record SubScore(
        String name,
        int score,
        String band,
        List<String> reasons,
        List<String> missingEvidence
) {
    public SubScore {
        reasons = reasons == null ? List.of() : List.copyOf(reasons);
        missingEvidence = missingEvidence == null ? List.of() : List.copyOf(missingEvidence);
    }
}
