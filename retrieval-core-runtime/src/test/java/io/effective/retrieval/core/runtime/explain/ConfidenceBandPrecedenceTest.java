package io.effective.retrieval.core.runtime.explain;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 182 (T004 / R2) — the headline aggregate band is the band of the hop with the MINIMUM
 * {@code Link.precedence} (MANUAL=4 > EXACT=3 > INFERRED=2 > HEURISTIC=1). It is NEVER derived from a
 * multiplicative weight and NEVER from {@code Confidence.weight()}. Pins every pairwise weakest outcome
 * plus the corrected worked example: {@code [EXACT, MANUAL]} → EXACT (precedence 3 < MANUAL 4).
 */
class ConfidenceBandPrecedenceTest {

    @Test
    void weakestOfSingleHopIsThatHop() {
        for (Confidence c : Confidence.values()) {
            assertThat(ConfidenceBands.weakest(List.of(c.name()))).isEqualTo(c.name());
        }
    }

    @Test
    void workedExample_exactThenManual_resolvesToExact_notManual() {
        assertThat(ConfidenceBands.weakest(List.of("EXACT", "MANUAL"))).isEqualTo("EXACT");
        assertThat(ConfidenceBands.weakest(List.of("MANUAL", "EXACT"))).isEqualTo("EXACT");
    }

    @Test
    void everyPairwiseWeakestMatchesLinkPrecedenceOrdering() {
        // Link.precedence: MANUAL=4 > EXACT=3 > INFERRED=2 > HEURISTIC=1. Min-precedence wins.
        assertThat(ConfidenceBands.weakest(List.of("MANUAL", "EXACT"))).isEqualTo("EXACT");
        assertThat(ConfidenceBands.weakest(List.of("MANUAL", "INFERRED"))).isEqualTo("INFERRED");
        assertThat(ConfidenceBands.weakest(List.of("MANUAL", "HEURISTIC"))).isEqualTo("HEURISTIC");
        assertThat(ConfidenceBands.weakest(List.of("EXACT", "INFERRED"))).isEqualTo("INFERRED");
        assertThat(ConfidenceBands.weakest(List.of("EXACT", "HEURISTIC"))).isEqualTo("HEURISTIC");
        assertThat(ConfidenceBands.weakest(List.of("INFERRED", "HEURISTIC"))).isEqualTo("HEURISTIC");
    }

    @Test
    void weakestOfManyPicksTheLeastTrusted() {
        assertThat(ConfidenceBands.weakest(List.of("MANUAL", "EXACT", "INFERRED", "HEURISTIC")))
                .isEqualTo("HEURISTIC");
        assertThat(ConfidenceBands.weakest(List.of("MANUAL", "EXACT", "INFERRED")))
                .isEqualTo("INFERRED");
        assertThat(ConfidenceBands.weakest(List.of("MANUAL", "MANUAL"))).isEqualTo("MANUAL");
    }

    @Test
    void weakestIsNotTheMultiplicativeWeightOrdering() {
        // The multiplicative weight (EXACT=1.0, MANUAL=0.9, INFERRED=0.8, HEURISTIC=0.6) would rank
        // MANUAL below EXACT — but the band MUST NOT use that ordering. [EXACT, MANUAL] → EXACT proves
        // the band uses precedence (MANUAL strongest), not weight (EXACT strongest).
        assertThat(ConfidenceBands.weakest(List.of("EXACT", "MANUAL"))).isNotEqualTo("MANUAL");
        assertThat(ConfidenceBands.weakest(List.of("EXACT", "MANUAL"))).isEqualTo("EXACT");
    }

    @Test
    void emptyPathYieldsNullWeakest() {
        assertThat(ConfidenceBands.weakest(List.of())).isNull();
    }
}
