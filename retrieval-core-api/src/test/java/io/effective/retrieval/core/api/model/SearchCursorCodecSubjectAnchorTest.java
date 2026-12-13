package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 402 (FR-012): the cursor fingerprint carries {@code subjectAnchor} under the same
 * backward-compatible rule as {@code subjectSeed} and {@code memberSeed} — a discriminator is appended
 * ONLY when the control is on, so the default-off value serialises byte-identically to the pre-402
 * fingerprint and every legacy cursor still validates. The read model passes {@code withSubjectAnchor(false)}
 * unless the step APPLIED (the served order changed), so a not-applied request mints the control-off cursor.
 */
class SearchCursorCodecSubjectAnchorTest {

    private static final String QUERY = "lost confirms channel Orchestrator";
    private static final String KIND = "java.class";

    private static RetrievalControls servedPosture() {
        return RetrievalControls.defaults().withGraphExpand(true).withSubjectSeed(true);
    }

    @Test
    void absentEqualsExplicitFalseSoLegacyCursorsAreUnchanged() {
        RetrievalControls off = servedPosture();
        RetrievalControls explicitFalse = off.withSubjectAnchor(false);

        assertThat(SearchCursorCodec.fingerprint(QUERY, KIND, null, explicitFalse))
                .isEqualTo(SearchCursorCodec.fingerprint(QUERY, KIND, null, off));
    }

    @Test
    void anAppliedPromotionDivergesFromControlOff() {
        RetrievalControls off = servedPosture();
        RetrievalControls on = off.withSubjectAnchor(true);

        assertThat(SearchCursorCodec.fingerprint(QUERY, KIND, null, on))
                .isNotEqualTo(SearchCursorCodec.fingerprint(QUERY, KIND, null, off));
    }

    @Test
    void theAppliedTokenNamesTheOrderingAndIsNotThePre481Token() {
        // Feature 481 (FR-009). Builds before 481 minted the bare token for an applied head insertion. The
        // token now names the ordering, so those cursors' fingerprints cannot match one minted here.
        // Feature 483 (FR-007) renamed it again: only named type subjects anchor, and the read model adds
        // a digest of the exact executed query and the anchored ids (SearchCursorCodecNamedAnchorTest).
        // (The behavioural guard is the pinned earlier-build cursors in RetrievalServiceSubjectAnchorTest.)
        assertThat(SearchCursorCodec.SUBJECT_ANCHOR_TOKEN).isEqualTo("subjectAnchor=named-below-leading");
    }

    @Test
    void subjectAnchorSubjectSeedAndMemberSeedDiscriminatorsAreIndependent() {
        RetrievalControls base = RetrievalControls.defaults().withGraphExpand(true);
        String none = SearchCursorCodec.fingerprint(QUERY, KIND, null, base);
        String seedOnly = SearchCursorCodec.fingerprint(QUERY, KIND, null, base.withSubjectSeed(true));
        String memberOnly = SearchCursorCodec.fingerprint(QUERY, KIND, null, base.withMemberSeed(true));
        String anchorOnly = SearchCursorCodec.fingerprint(QUERY, KIND, null, base.withSubjectAnchor(true));
        String seedAndAnchor = SearchCursorCodec.fingerprint(QUERY, KIND, null,
                base.withSubjectSeed(true).withSubjectAnchor(true));
        String all = SearchCursorCodec.fingerprint(QUERY, KIND, null,
                base.withSubjectSeed(true).withMemberSeed(true).withSubjectAnchor(true));

        assertThat(Set.of(none, seedOnly, memberOnly, anchorOnly, seedAndAnchor, all)).hasSize(6);
    }

    @Test
    void theDiscriminatorIsStableAcrossRepeatedComputation() {
        RetrievalControls on = servedPosture().withSubjectAnchor(true);

        assertThat(SearchCursorCodec.fingerprint(QUERY, KIND, null, on))
                .isEqualTo(SearchCursorCodec.fingerprint(QUERY, KIND, null, on));
    }

    @Test
    void theTokenDoesNotDependOnTheOtherStrategyNamesBeingSet() {
        // The token sits between memberSeed and appendixPlacement in the payload; it must not swallow or
        // be swallowed by the strategy-name tokens that follow it.
        RetrievalControls base = servedPosture().withSubjectAnchor(true);
        String plain = SearchCursorCodec.fingerprint(QUERY, KIND, null, base);
        String withPlacement = SearchCursorCodec.fingerprint(QUERY, KIND, null,
                base.withAppendixPlacement("trailing"));
        String withoutAnchorWithPlacement = SearchCursorCodec.fingerprint(QUERY, KIND, null,
                servedPosture().withAppendixPlacement("trailing"));

        assertThat(withPlacement).isNotEqualTo(plain);
        assertThat(withPlacement).isNotEqualTo(withoutAnchorWithPlacement);
    }
}
