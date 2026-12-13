package io.effective.retrieval.core.runtime.recommendtests;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Feature 152 T005 (FND, FR-004/FR-006) — the evidence-kind {@link Tier} enum: labels, order, strongest. */
class TierTest {

    @Test
    void parseAcceptsEvidenceKindLabelsOnly() {
        assertThat(Tier.parse("call-evidence")).isEqualTo(Tier.CALL_EVIDENCE);
        assertThat(Tier.parse("class-naming")).isEqualTo(Tier.CLASS_NAMING);
        assertThat(Tier.parse("impact-radius")).isEqualTo(Tier.IMPACT_RADIUS);
    }

    @Test
    void parseRejectsTierRanksAndConfidencesAndNull() {
        assertThatThrownBy(() -> Tier.parse("tier1")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Tier.parse("EXACT")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Tier.parse("INFERRED")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Tier.parse(null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void orderIsEvidenceSemanticsNotConfidenceRank() {
        // call-evidence (reaches the code) STRONGER than class-naming (a name guess) STRONGER than radius.
        assertThat(Tier.CALL_EVIDENCE.order()).isLessThan(Tier.CLASS_NAMING.order());
        assertThat(Tier.CLASS_NAMING.order()).isLessThan(Tier.IMPACT_RADIUS.order());
    }

    @Test
    void labelRoundTrips() {
        for (Tier tier : Tier.values()) {
            assertThat(Tier.parse(tier.label())).isEqualTo(tier);
        }
    }

    @Test
    void strongestPicksTheLowerOrderTierAndIsNullSafe() {
        assertThat(Tier.strongest(Tier.CLASS_NAMING, Tier.CALL_EVIDENCE)).isEqualTo(Tier.CALL_EVIDENCE);
        assertThat(Tier.strongest(Tier.IMPACT_RADIUS, Tier.CLASS_NAMING)).isEqualTo(Tier.CLASS_NAMING);
        assertThat(Tier.strongest(null, Tier.IMPACT_RADIUS)).isEqualTo(Tier.IMPACT_RADIUS);
        assertThat(Tier.strongest(Tier.CALL_EVIDENCE, null)).isEqualTo(Tier.CALL_EVIDENCE);
    }
}
