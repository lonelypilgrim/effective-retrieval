package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 364 — the {@code appendixWindow} component: its default, its back-compatibility, and the
 * one hazard this record's shape guarantees.
 *
 * <p>Every {@code withX} re-invokes the canonical constructor listing all 27 components positionally,
 * so a new component must be threaded through all nineteen of them. Feature 310's {@code
 * withPhaseFilter} silently dropped its new control past a fully green build, which is why
 * {@code RetrievalControlsBuilderPreservationTest} exists and covers this component reflectively.
 * What is added here is the narrower set of claims that test cannot make.
 */
class RetrievalControlsAppendixWindowTest {

    @Test
    @DisplayName("the record default is unset — the shipped behaviour is unchanged")
    void theRecordDefaultIsUnset() {
        assertThat(RetrievalControls.defaults().appendixWindow()).isNull();
    }

    @Test
    @DisplayName("the 26-arg constructor still compiles and leaves the window unset")
    void thePriorCanonicalSignatureStillWorks() {
        // Back-compatibility as an executable claim rather than a comment: the 26-arg form is the
        // signature every pre-364 positional call site used.
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200, true,
                Set.of(), Set.of(), DetailLevel.STANDARD, QueryFilters.empty(), false, false, false,
                null, Set.of(), false, false, true, false, false, false, null, null, false, false);

        assertThat(controls.appendixWindow()).isNull();
        assertThat(controls.appendixPlacement()).isNull();
        assertThat(controls.tieBreak()).isNull();
    }

    @Test
    @DisplayName("no validation — an unknown value survives to be resolved at request time")
    void anUnknownValueIsNotRejectedAtConstruction() {
        // Deliberate, and the same choice appendixPlacement and tieBreak made: rejecting here would
        // turn a typo into a failed retrieval, where the contract says it degrades to the default and
        // the response names what ran.
        assertThat(RetrievalControls.defaults().withAppendixWindow("no-such-window").appendixWindow())
                .isEqualTo("no-such-window");
        assertThat(RetrievalControls.defaults().withAppendixWindow("").appendixWindow()).isEmpty();
    }

    @Test
    @DisplayName("withAppendixWindow preserves every other component, including its two siblings")
    void withAppendixWindowPreservesTheOtherControls() {
        RetrievalControls before = RetrievalControls.defaults()
                .withGraphExpand(true)
                .withImplExpand(true)
                .withSubjectSeed(true)
                .withMemberSeed(true)
                .withAppendixPlacement("trailing")
                .withTieBreak("alphabetical")
                .withPhaseFilter(Set.of(MatchPhase.GRAPH))
                .withMinConfidence(Confidence.EXACT)
                .withMaxResults(7);

        RetrievalControls after = before.withAppendixWindow("additive");

        assertThat(after.appendixWindow()).isEqualTo("additive");
        assertThat(after.withAppendixWindow(before.appendixWindow())).isEqualTo(before);
    }

    @Test
    @DisplayName("the window survives every OTHER withX — the 310 defect, in the new direction")
    void everyOtherWitherPreservesTheWindow() {
        // Feature 310's defect was a wither that dropped the NEW control. This asserts the converse
        // for a representative spread of witherers, including withPhaseFilter — the one whose
        // different line-wrapping means a mechanical edit across the others would have skipped it.
        RetrievalControls base = RetrievalControls.defaults().withAppendixWindow("additive");

        assertThat(base.withPhaseFilter(Set.of(MatchPhase.GRAPH)).appendixWindow()).isEqualTo("additive");
        assertThat(base.withMaxResults(5).appendixWindow()).isEqualTo("additive");
        assertThat(base.withGraphExpand(true).appendixWindow()).isEqualTo("additive");
        assertThat(base.withTieBreak("alphabetical").appendixWindow()).isEqualTo("additive");
        assertThat(base.withAppendixPlacement("trailing").appendixWindow()).isEqualTo("additive");
        assertThat(base.withMinConfidence(Confidence.EXACT).appendixWindow()).isEqualTo("additive");
        assertThat(base.withIncludeMay(true).appendixWindow()).isEqualTo("additive");
        assertThat(base.withDetailLevel(DetailLevel.FULL).appendixWindow()).isEqualTo("additive");
    }
}
