package io.effective.retrieval.core.api.model.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 212 (RC1a): construction, null-safety, defensive copy, and factory contracts for the
 * request-side review records {@link ReviewTarget}, {@link ReviewFragment}, {@link ReviewControls},
 * and {@link ReviewExecution}.
 */
class ReviewRequestModelTest {

    // ---- ReviewTarget -----------------------------------------------------

    @Test
    void reviewTargetTrimsRefAndKeepsKind() {
        ReviewTarget t = new ReviewTarget("  io.Foo  ", TargetKind.ARTIFACT_ID);
        assertThat(t.ref()).isEqualTo("io.Foo");
        assertThat(t.kind()).isEqualTo(TargetKind.ARTIFACT_ID);
    }

    @Test
    void reviewTargetNullRefBecomesEmpty() {
        ReviewTarget t = new ReviewTarget(null, TargetKind.NAME);
        assertThat(t.ref()).isEmpty();
    }

    @Test
    void reviewTargetRejectsNullKind() {
        assertThatThrownBy(() -> new ReviewTarget("x", null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("kind");
    }

    // ---- ReviewFragment ---------------------------------------------------

    @Test
    void reviewFragmentTrimsTextualFieldsAndPreservesText() {
        ReviewFragment f = new ReviewFragment(
                "  f1  ", "  source  ", "  io.Foo  ", "  src/Foo.java  ",
                "  120-180  ", "  java  ", "  body has spaces  ");
        assertThat(f.fragmentId()).isEqualTo("f1");
        assertThat(f.type()).isEqualTo("source");
        assertThat(f.mapsTo()).isEqualTo("io.Foo");
        assertThat(f.path()).isEqualTo("src/Foo.java");
        assertThat(f.lines()).isEqualTo("120-180");
        assertThat(f.language()).isEqualTo("java");
        // text is preserved verbatim (only nulled to "" when null), not trimmed.
        assertThat(f.text()).isEqualTo("  body has spaces  ");
    }

    @Test
    void reviewFragmentNullsBecomeEmptyStrings() {
        ReviewFragment f = new ReviewFragment(null, null, null, null, null, null, null);
        assertThat(f.fragmentId()).isEmpty();
        assertThat(f.type()).isEmpty();
        assertThat(f.mapsTo()).isEmpty();
        assertThat(f.path()).isEmpty();
        assertThat(f.lines()).isEmpty();
        assertThat(f.language()).isEmpty();
        assertThat(f.text()).isEmpty();
    }

    // ---- ReviewControls ---------------------------------------------------

    @Test
    void reviewControlsDefaultsMatchDocumentedRc1Values() {
        ReviewControls c = ReviewControls.defaults();
        assertThat(c.include()).isEmpty();
        assertThat(c.neighborhoodHops()).isEqualTo(1);
        assertThat(c.minConfidence()).isEqualTo(Confidence.INFERRED);
        assertThat(c.maxContextItems()).isEqualTo(50);
        assertThat(c.maxResponseSize()).isEqualTo(32768);
        assertThat(c.perSectionCap()).isEqualTo(25);
    }

    @Test
    void reviewControlsConstantsHoldExactDefaults() {
        assertThat(ReviewControls.DEFAULT_MAX_RESPONSE_SIZE).isEqualTo(32768);
        assertThat(ReviewControls.DEFAULT_PER_SECTION_CAP).isEqualTo(25);
        assertThat(ReviewControls.DEFAULT_MAX_CONTEXT_ITEMS).isEqualTo(50);
        assertThat(ReviewControls.DEFAULT_NEIGHBORHOOD_HOPS).isEqualTo(1);
    }

    @Test
    void reviewControlsRoundTripsExplicitValues() {
        ReviewControls c = new ReviewControls(
                List.of("structure", "coverage"), 2, Confidence.EXACT, 30, 8192, 12);
        assertThat(c.include()).containsExactly("structure", "coverage");
        assertThat(c.neighborhoodHops()).isEqualTo(2);
        assertThat(c.minConfidence()).isEqualTo(Confidence.EXACT);
        assertThat(c.maxContextItems()).isEqualTo(30);
        assertThat(c.maxResponseSize()).isEqualTo(8192);
        assertThat(c.perSectionCap()).isEqualTo(12);
    }

    @Test
    void reviewControlsNullIncludeBecomesEmpty() {
        ReviewControls c = new ReviewControls(null, 1, Confidence.INFERRED, 50, 32768, 25);
        assertThat(c.include()).isEmpty();
    }

    @Test
    void reviewControlsNullMinConfidenceDefaultsToInferred() {
        ReviewControls c = new ReviewControls(List.of(), 1, null, 50, 32768, 25);
        assertThat(c.minConfidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void reviewControlsIncludeIsDefensiveCopyOfInput() {
        List<String> input = new ArrayList<>(List.of("structure"));
        ReviewControls c = new ReviewControls(input, 1, Confidence.INFERRED, 50, 32768, 25);
        input.add("mutated");
        assertThat(c.include()).containsExactly("structure");
    }

    @Test
    void reviewControlsIncludeIsUnmodifiable() {
        ReviewControls c = new ReviewControls(List.of("structure"), 1, Confidence.INFERRED, 50, 32768, 25);
        assertThatThrownBy(() -> c.include().add("x"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    // ---- ReviewExecution --------------------------------------------------

    @Test
    void reviewExecutionDefaultsArePacketOnlyLocalEmpty() {
        ReviewExecution e = ReviewExecution.defaults();
        assertThat(e.mode()).isEqualTo("packet-only");
        assertThat(e.backend()).isEqualTo("local");
        assertThat(e.dimensions()).isEmpty();
    }

    @Test
    void reviewExecutionModeConstants() {
        assertThat(ReviewExecution.MODE_PACKET_ONLY).isEqualTo("packet-only");
        assertThat(ReviewExecution.MODE_ADVISORY).isEqualTo("advisory");
    }

    @Test
    void reviewExecutionTrimsAndPreservesExplicitValues() {
        ReviewExecution e = new ReviewExecution("  advisory  ", "  remote  ", List.of("security"));
        assertThat(e.mode()).isEqualTo("advisory");
        assertThat(e.backend()).isEqualTo("remote");
        assertThat(e.dimensions()).containsExactly("security");
    }

    @Test
    void reviewExecutionBlankModeAndBackendFallBackToDefaults() {
        ReviewExecution e = new ReviewExecution("   ", "   ", null);
        assertThat(e.mode()).isEqualTo("packet-only");
        assertThat(e.backend()).isEqualTo("local");
        assertThat(e.dimensions()).isEmpty();
    }

    @Test
    void reviewExecutionNullModeAndBackendFallBackToDefaults() {
        ReviewExecution e = new ReviewExecution(null, null, null);
        assertThat(e.mode()).isEqualTo("packet-only");
        assertThat(e.backend()).isEqualTo("local");
    }

    @Test
    void reviewExecutionDimensionsAreDefensiveCopyAndUnmodifiable() {
        List<String> input = new ArrayList<>(List.of("a"));
        ReviewExecution e = new ReviewExecution("advisory", "local", input);
        input.add("b");
        assertThat(e.dimensions()).containsExactly("a");
        assertThatThrownBy(() -> e.dimensions().add("c"))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
