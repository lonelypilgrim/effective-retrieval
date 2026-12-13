package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 310 — {@code appendixPlacement} in the cursor fingerprint.
 *
 * <p>Written after the mandatory final review found the guard MISSING: the codec stopped at the
 * {@code memberSeed} discriminator, so every placement minted the same fingerprint and the
 * service's whole no-effect predicate was dead code. Replaying a {@code trailing} cursor against a
 * {@code reserved-budget} page then duplicated rows and silently SKIPPED the graph rows the agent
 * asked for — with no diagnostic, because the offset itself stayed valid.
 *
 * <p>Every other fingerprint-bearing control (280, 293, 299, 309) has a codec-level test of exactly
 * this shape. This restores the pattern for 310, so the guard cannot go missing again without a red
 * test at the layer that owns it.
 */
class SearchCursorCodecAppendixPlacementTest {

    private static RetrievalControls base() {
        return RetrievalControls.defaults().withGraphExpand(true);
    }

    private static String fingerprint(RetrievalControls controls) {
        return SearchCursorCodec.fingerprint("PatientService callers", null, null, controls);
    }

    // ------------------------------------------------------------------ byte-identity (FR-008)

    @Test
    void unsetProducesThePreFeaturePayload() {
        // The release-blocker property: an unset placement must fold to exactly the payload the
        // pre-310 build produced, so the default path's cursors are unchanged.
        assertThat(fingerprint(base().withAppendixPlacement(null)))
                .isEqualTo(fingerprint(base()));
    }

    @Test
    void blankIsTreatedAsUnset() {
        assertThat(fingerprint(base().withAppendixPlacement("")))
                .isEqualTo(fingerprint(base()));
        assertThat(fingerprint(base().withAppendixPlacement("   ")))
                .isEqualTo(fingerprint(base()));
    }

    // ------------------------------------------------------------------ divergence (FR-007)

    @Test
    void distinctOrderingsProduceDistinctFingerprints() {
        String unset = fingerprint(base());
        String trailing = fingerprint(base().withAppendixPlacement("trailing"));
        String reserved = fingerprint(base().withAppendixPlacement("reserved-budget:budget=10:offset=10"));

        assertThat(trailing).isNotEqualTo(unset);
        assertThat(reserved).isNotEqualTo(unset);
        assertThat(reserved).isNotEqualTo(trailing);
    }

    @Test
    void theSameOrderingProducesTheSameFingerprint() {
        // Determinism: the codec must be a pure function of the token, so page N and N+1 agree.
        assertThat(fingerprint(base().withAppendixPlacement("trailing")))
                .isEqualTo(fingerprint(base().withAppendixPlacement("trailing")));
    }

    @Test
    void differentEffectiveParametersOfTheSameStrategyDiverge() {
        // The I1 property: reserved-budget's effective offset/budget are functions of maxResults,
        // and maxResults is deliberately EXCLUDED from this fingerprint. The token carries them, so
        // two windows that yield different orderings cannot collide.
        String narrow = fingerprint(base().withAppendixPlacement("reserved-budget:budget=4:offset=1"));
        String wide = fingerprint(base().withAppendixPlacement("reserved-budget:budget=10:offset=10"));

        assertThat(narrow).isNotEqualTo(wide);
    }

    // ------------------------------------------------------------------ independence

    @Test
    void placementFoldsInIndependentlyOfTheOtherControls() {
        // It must not alias with subjectSeed/memberSeed — a request differing only in placement and
        // a request differing only in seeding must not collide.
        String placementOnly = fingerprint(base().withAppendixPlacement("trailing"));
        String seedOnly = fingerprint(base().withSubjectSeed(true));
        String both = fingerprint(base().withAppendixPlacement("trailing").withSubjectSeed(true));

        assertThat(placementOnly).isNotEqualTo(seedOnly);
        assertThat(both).isNotEqualTo(placementOnly);
        assertThat(both).isNotEqualTo(seedOnly);
    }
}
