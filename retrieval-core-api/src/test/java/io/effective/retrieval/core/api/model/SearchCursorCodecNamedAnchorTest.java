package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 483 (FR-007, plan D3): an applied subject-anchor cursor carries a digest of the EXACT executed
 * query and the sorted anchored ids. The fingerprint lower-cases the query, while the named rule is
 * case-sensitive, so two applied case twins would otherwise share a fingerprint and page each other's
 * order silently.
 */
class SearchCursorCodecNamedAnchorTest {

    private static final String QUERY = "lost confirms channel Orchestrator";
    private static final String KIND = "java.class";

    private static RetrievalControls servedPosture() {
        return RetrievalControls.defaults().withGraphExpand(true).withSubjectSeed(true);
    }

    /**
     * Fingerprints minted by the pre-483 codec (branch head {@code a23d6c6fb}; the codec is unchanged since
     * 481) for requests with the anchor OFF or not applied. Recorded once from that build and never
     * regenerated: FR-007 requires these bytes to stay as they are.
     */
    private static final String PRE_483_SERVED_POSTURE_OFF =
            "d7c9298017093a87babf60c8afb53e8a0bd81de65ac275c0f1e83acbb138ada7";
    private static final String PRE_483_DEFAULTS =
            "e03e7cbbbed1e631f10f996320a44bc5ac27f503070ce81cff097eeaef14e830";

    @Test
    void offAndNotAppliedFingerprintsAreThePre483Bytes() {
        assertThat(SearchCursorCodec.fingerprint(QUERY, KIND, null, servedPosture()))
                .isEqualTo(PRE_483_SERVED_POSTURE_OFF);
        assertThat(SearchCursorCodec.fingerprint(QUERY, null, null, RetrievalControls.defaults()))
                .isEqualTo(PRE_483_DEFAULTS);
    }

    @Test
    void theDigestOverloadWithTheControlOffIgnoresTheDigest() {
        String digest = SearchCursorCodec.subjectAnchorDigest(QUERY, List.of("java.class:Orchestrator"));

        assertThat(SearchCursorCodec.fingerprint(QUERY, KIND, null, servedPosture(), digest))
                .isEqualTo(SearchCursorCodec.fingerprint(QUERY, KIND, null, servedPosture(), null))
                .isEqualTo(PRE_483_SERVED_POSTURE_OFF);
    }

    @Test
    void theAppliedTokenIsTheNamedTokenAndNotThe481Token() {
        assertThat(SearchCursorCodec.SUBJECT_ANCHOR_TOKEN).isEqualTo("subjectAnchor=named-below-leading");
        assertThat(SearchCursorCodec.SUBJECT_ANCHOR_TOKEN).isNotEqualTo("subjectAnchor=below-leading");
    }

    @Test
    void theDigestIsSixteenHexOfTheExactQueryAndTheSortedIds() throws Exception {
        String expected = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                "Foo Bar\n\njava.class:Bar\njava.class:Foo".getBytes(StandardCharsets.UTF_8))).substring(0, 16);

        assertThat(SearchCursorCodec.subjectAnchorDigest("Foo Bar", List.of("java.class:Foo", "java.class:Bar")))
                .isEqualTo(expected)
                .isEqualTo(SearchCursorCodec.subjectAnchorDigest("Foo Bar",
                        List.of("java.class:Bar", "java.class:Foo")));
    }

    @Test
    void theDigestKeepsTheQueryCaseAndItsSurroundingWhiteSpace() {
        List<String> ids = List.of("java.class:Bar");

        assertThat(SearchCursorCodec.subjectAnchorDigest("Foo Bar", ids))
                .isNotEqualTo(SearchCursorCodec.subjectAnchorDigest("FOO Bar", ids))
                .isNotEqualTo(SearchCursorCodec.subjectAnchorDigest(" Foo Bar", ids));
    }

    @Test
    void caseTwinsWithTheSameAnchorsGetDifferentAppliedFingerprints() {
        RetrievalControls on = servedPosture().withSubjectAnchor(true);
        List<String> ids = List.of("java.class:Bar");
        // Precondition: without the digest the codec cannot tell the twins apart.
        assertThat(SearchCursorCodec.fingerprint("Foo Bar", KIND, null, on))
                .isEqualTo(SearchCursorCodec.fingerprint("FOO Bar", KIND, null, on));

        assertThat(SearchCursorCodec.fingerprint("Foo Bar", KIND, null, on,
                SearchCursorCodec.subjectAnchorDigest("Foo Bar", ids)))
                .isNotEqualTo(SearchCursorCodec.fingerprint("FOO Bar", KIND, null, on,
                        SearchCursorCodec.subjectAnchorDigest("FOO Bar", ids)));
    }

    @Test
    void caseTwinsWithDifferentAnchorsGetDifferentAppliedFingerprints() {
        RetrievalControls on = servedPosture().withSubjectAnchor(true);

        assertThat(SearchCursorCodec.fingerprint("Foo Bar", KIND, null, on,
                SearchCursorCodec.subjectAnchorDigest("Foo Bar", List.of("java.class:Foo", "java.class:Bar"))))
                .isNotEqualTo(SearchCursorCodec.fingerprint("FOO Bar", KIND, null, on,
                        SearchCursorCodec.subjectAnchorDigest("FOO Bar", List.of("java.class:Bar"))));
    }

    @Test
    void anAppliedFingerprintDiffersFromOffFromTheBareTokenAndIsStable() {
        RetrievalControls on = servedPosture().withSubjectAnchor(true);
        String digest = SearchCursorCodec.subjectAnchorDigest(QUERY, List.of("java.class:Orchestrator"));
        String applied = SearchCursorCodec.fingerprint(QUERY, KIND, null, on, digest);

        assertThat(applied)
                .isNotEqualTo(PRE_483_SERVED_POSTURE_OFF)
                .isNotEqualTo(SearchCursorCodec.fingerprint(QUERY, KIND, null, on))
                .isEqualTo(SearchCursorCodec.fingerprint(QUERY, KIND, null, on, digest));
    }
}
