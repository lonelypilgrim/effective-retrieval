package io.effective.retrieval.mcp.render;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import org.junit.jupiter.api.Test;

/**
 * CG3 (275, Phase 8 / FR-013 / SC-005, blast row F1) — must-stay-INERT: the no-default
 * {@link ConfidenceBand#fromConfidence} switch already maps {@code EXACT → HIGH}. A bytecode-confirmed
 * {@code calls} edge (now EXACT) renders in the HIGH band, consistent with every other EXACT fact; this needs
 * no edit because the band reuses the existing EXACT value rather than adding a new constant (which would have
 * broken this exhaustive switch at compile time).
 */
class CallsBandRenderInertTest {

    @Test
    void exactConfidenceRendersHighBandInert() {
        assertThat(ConfidenceBand.fromConfidence(Confidence.EXACT)).isEqualTo(ConfidenceBand.HIGH);
        // The other bands are unchanged — a confirmed calls edge is the only thing that moves INTO HIGH.
        assertThat(ConfidenceBand.fromConfidence(Confidence.INFERRED)).isEqualTo(ConfidenceBand.MEDIUM);
        assertThat(ConfidenceBand.fromConfidence(Confidence.HEURISTIC)).isEqualTo(ConfidenceBand.LOW);
        assertThat(ConfidenceBand.fromConfidence(Confidence.MANUAL)).isEqualTo(ConfidenceBand.HIGH);
    }
}
