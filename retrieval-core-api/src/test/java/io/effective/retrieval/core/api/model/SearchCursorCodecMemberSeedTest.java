package io.effective.retrieval.core.api.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 309 (C8 / FR-015): the {@code memberSeed} cursor discriminator.
 *
 * <p>Member seeding changes result composition, so a cursor minted with it on must not be replayable
 * against a page computed without it. But a request where it had NO effect must mint the control-off
 * cursor, or every inert request would paginate differently for no reason — so the service feeds this
 * codec a POST-EXPANSION effective control, and the no-effect case arrives as
 * {@code withMemberSeed(false)}.
 */
class SearchCursorCodecMemberSeedTest {

    private static final String QUERY = "PatientService callers";
    private static final String KIND = "java.method";

    private static RetrievalControls graphConsuming() {
        return RetrievalControls.defaults().withGraphExpand(true).withSubjectSeed(true);
    }

    @Test
    void absentEqualsExplicitFalseSoLegacyCursorsAreUnchanged() {
        RetrievalControls off = graphConsuming();
        RetrievalControls explicitFalse = off.withMemberSeed(false);

        assertThat(SearchCursorCodec.fingerprint(QUERY, KIND, null, explicitFalse))
                .isEqualTo(SearchCursorCodec.fingerprint(QUERY, KIND, null, off));
    }

    @Test
    void effectiveMemberSeedingDivergesFromControlOff() {
        RetrievalControls off = graphConsuming();
        RetrievalControls on = off.withMemberSeed(true);

        assertThat(SearchCursorCodec.fingerprint(QUERY, KIND, null, on))
                .isNotEqualTo(SearchCursorCodec.fingerprint(QUERY, KIND, null, off));
    }

    @Test
    void memberSeedAndSubjectSeedDiscriminatorsAreIndependent() {
        // Four distinct states must produce four distinct fingerprints: folding memberSeed into the
        // subjectSeed token would make "subject only" and "subject + member" collide, and a cursor
        // minted under one would silently replay against the other's page.
        RetrievalControls base = RetrievalControls.defaults().withGraphExpand(true);
        String neither = SearchCursorCodec.fingerprint(QUERY, KIND, null, base);
        String subjectOnly = SearchCursorCodec.fingerprint(QUERY, KIND, null, base.withSubjectSeed(true));
        String memberOnly = SearchCursorCodec.fingerprint(QUERY, KIND, null, base.withMemberSeed(true));
        String both = SearchCursorCodec.fingerprint(QUERY, KIND, null,
                base.withSubjectSeed(true).withMemberSeed(true));

        assertThat(java.util.Set.of(neither, subjectOnly, memberOnly, both)).hasSize(4);
    }

    @Test
    void theDiscriminatorIsStableAcrossRepeatedComputation() {
        RetrievalControls on = graphConsuming().withMemberSeed(true);

        assertThat(SearchCursorCodec.fingerprint(QUERY, KIND, null, on))
                .isEqualTo(SearchCursorCodec.fingerprint(QUERY, KIND, null, on));
    }
}
