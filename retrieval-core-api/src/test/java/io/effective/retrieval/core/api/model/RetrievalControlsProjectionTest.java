package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 179 (US5 / FR-038): {@code RetrievalControls.detailLevel}. The single default is now
 * {@link DetailLevel#STANDARD} (replacing the legacy {@code Projection.FULL} default; STANDARD is
 * byte-identical to the legacy CONCISE effective default). The convenience/compact constructors
 * default a missing detail level to STANDARD; the 10-arg constructor threads an explicit level.
 */
class RetrievalControlsProjectionTest {

    @Test
    void defaultsUseStandardDetailLevel() {
        assertThat(RetrievalControls.defaults().detailLevel()).isEqualTo(DetailLevel.STANDARD);
    }

    @Test
    void nineArgConvenienceConstructorDefaultsToStandardAndPreservesOtherFields() {
        RetrievalControls controls = new RetrievalControls(0.3, 15, 4096, 6, 7, 100, false,
                Set.of("calls"), Set.of("java.method"));

        assertThat(controls.detailLevel()).isEqualTo(DetailLevel.STANDARD);
        assertThat(controls.minScore()).isEqualTo(0.3);
        assertThat(controls.maxResults()).isEqualTo(15);
        assertThat(controls.maxResponseSize()).isEqualTo(4096);
        assertThat(controls.maxHops()).isEqualTo(6);
        assertThat(controls.maxDepth()).isEqualTo(7);
        assertThat(controls.bm25MaxCandidates()).isEqualTo(100);
        assertThat(controls.includeLowConfidence()).isFalse();
        assertThat(controls.allowedLinkTypes()).containsExactly("calls");
        assertThat(controls.intermediateKinds()).containsExactly("java.method");
    }

    @Test
    void tenArgConstructorThreadsExplicitDetailLevel() {
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200, true,
                Set.of(), Set.of(), DetailLevel.FULL);

        assertThat(controls.detailLevel()).isEqualTo(DetailLevel.FULL);
        assertThat(controls.maxResults()).isEqualTo(20);
    }

    @Test
    void nullDetailLevelInTenArgConstructorDefaultsToStandard() {
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200, true,
                Set.of(), Set.of(), (DetailLevel) null);

        assertThat(controls.detailLevel()).isEqualTo(DetailLevel.STANDARD);
    }
}
