package io.effective.retrieval.core.runtime.fixcontext.risk;

import java.util.List;
import java.util.Map;

/**
 * Feature 153 — the deterministic, rule-weighted change-risk block added to every ok-status
 * {@code assemble_fix_context} packet. A pure INTEGER projection of state 086 already gathers for a
 * {@code java.method} subject; the {@code overall} band is the MAX over the four weighted axis scores
 * (gate-2 C-1/C-2), and {@code dominantAxis} names the axis that produced that max (tie order
 * {@link ChangeRiskCodes#AXIS_ORDER}).
 *
 * <p>Bands order REVIEW ATTENTION, never a verdict (the load-bearing honesty property): the mandatory
 * {@link #basis} field says so, and {@code missingEvidence} on each sub-score honestly enumerates absent
 * signals.
 *
 * @param overall        the aggregate {@code {band, score}} (score = max weighted axis)
 * @param dominantAxis   the axis name that produced the overall max
 * @param subScores      the four sub-scores, in {@link ChangeRiskCodes#AXIS_ORDER}
 * @param weights        the echoed EFFECTIVE (validated) per-axis weights in integer basis points
 * @param basis          a mandatory non-empty disclaimer (attention-ordering, not a verdict)
 * @param configWarnings CLOSED config-diagnostics codes (empty on absent/valid config; gate-2 C-4)
 */
public record RiskBlock(
        Overall overall,
        String dominantAxis,
        List<SubScore> subScores,
        Map<String, Integer> weights,
        String basis,
        List<String> configWarnings
) {

    /** The mandatory, non-optional disclaimer (FR-010). */
    public static final String BASIS =
            "Risk bands order review attention and are not a verdict; derived only from indexed evidence.";

    public RiskBlock {
        subScores = subScores == null ? List.of() : List.copyOf(subScores);
        weights = weights == null ? Map.of() : Map.copyOf(weights);
        configWarnings = configWarnings == null ? List.of() : List.copyOf(configWarnings);
    }

    /** The aggregate overall score + its band. */
    public record Overall(String band, int score) {
    }
}
