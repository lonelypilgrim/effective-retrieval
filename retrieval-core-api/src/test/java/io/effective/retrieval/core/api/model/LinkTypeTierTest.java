package io.effective.retrieval.core.api.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Feature 371 — promoted verbatim from {@code WeightTierTest} in {@code retrieval-cluster-api}.
 *
 * <p>The weight assertions are unchanged and are load-bearing: SC-013 pins the clustering projection
 * byte-identical across the promotion, so a changed weight here is a silent behavioural change to
 * clustering rather than a refactor.
 */
class LinkTypeTierTest {

    @Test
    void enumHasExactlySevenValues() {
        assertThat(LinkTypeTier.values()).hasSize(7);
    }

    @Test
    void weightValuesAreCorrect() {
        assertEquals(1.00, LinkTypeTier.STRUCTURAL_STRONG.weight(), 0.001);
        assertEquals(0.80, LinkTypeTier.CROSS_STACK.weight(), 0.001);
        assertEquals(0.70, LinkTypeTier.DATA_ACCESS.weight(), 0.001);
        assertEquals(0.65, LinkTypeTier.STRUCTURAL_MEDIUM.weight(), 0.001);
        assertEquals(0.55, LinkTypeTier.TEST.weight(), 0.001);
        assertEquals(0.40, LinkTypeTier.CONFIG.weight(), 0.001);
        assertEquals(0.15, LinkTypeTier.WEAK.weight(), 0.001);
    }

    @Test
    void valuesAreStrictlyOrdered() {
        LinkTypeTier[] tiers = LinkTypeTier.values();
        for (int i = 0; i < tiers.length - 1; i++) {
            assertThat(tiers[i].weight())
                    .as("Expected %s (%.2f) > %s (%.2f)", tiers[i], tiers[i].weight(), tiers[i + 1], tiers[i + 1].weight())
                    .isGreaterThan(tiers[i + 1].weight());
        }
    }

    @Test
    void noTwoTiersShareAWeight() {
        LinkTypeTier[] tiers = LinkTypeTier.values();
        for (int i = 0; i < tiers.length; i++) {
            for (int j = i + 1; j < tiers.length; j++) {
                assertThat(tiers[i].weight())
                        .as("Expected %s and %s to have different weights", tiers[i], tiers[j])
                        .isNotEqualTo(tiers[j].weight());
            }
        }
    }

    @Test
    void weightBpMatchesTheBasisPointScaleTheExpansionPolicyUses() {
        // Feature 371: the tier-derived weight for a link type with no explicit entry. Exact values,
        // because a rounding change here silently reranks every newly followed edge.
        assertEquals(10_000, LinkTypeTier.STRUCTURAL_STRONG.weightBp());
        assertEquals(8_000, LinkTypeTier.CROSS_STACK.weightBp());
        assertEquals(7_000, LinkTypeTier.DATA_ACCESS.weightBp());
        assertEquals(6_500, LinkTypeTier.STRUCTURAL_MEDIUM.weightBp());
        assertEquals(5_500, LinkTypeTier.TEST.weightBp());
        assertEquals(4_000, LinkTypeTier.CONFIG.weightBp());
        assertEquals(1_500, LinkTypeTier.WEAK.weightBp());
    }
}
