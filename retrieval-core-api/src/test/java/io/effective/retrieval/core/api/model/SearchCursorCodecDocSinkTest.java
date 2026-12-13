package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 506 (FR-008, plan D4): {@code docSink} folds into the cursor fingerprint under the backward-compat
 * rule every discriminator follows: off adds nothing, and only {@code true} diverges. The read model passes
 * {@code true} only when the sink moved a row, so this class proves both directions of the token itself.
 * That control-off fingerprints are the pre-feature ones is also pinned end to end by the merge-base bytes
 * ({@code DocSinkMergeBaseBytesTest}), whose cursors are part of the captured responses.
 */
class SearchCursorCodecDocSinkTest {

    private static final String QUERY = "order retry backoff";

    @Test
    void offAddsNoDiscriminator() {
        RetrievalControls off = RetrievalControls.defaults();

        assertThat(SearchCursorCodec.fingerprint(QUERY, null, null, off.withDocSink(false)))
                .isEqualTo(SearchCursorCodec.fingerprint(QUERY, null, null, off));
    }

    @Test
    void onProducesADistinctFingerprintBothAloneAndBesideTheAnchorToken() {
        RetrievalControls off = RetrievalControls.defaults();
        RetrievalControls anchored = off.withSubjectAnchor(true);

        String plain = SearchCursorCodec.fingerprint(QUERY, null, null, off);
        String sunk = SearchCursorCodec.fingerprint(QUERY, null, null, off.withDocSink(true));
        String anchoredOnly = SearchCursorCodec.fingerprint(QUERY, null, null, anchored, "abc");
        String anchoredSunk = SearchCursorCodec.fingerprint(QUERY, null, null, anchored.withDocSink(true), "abc");

        assertThat(sunk).isNotEqualTo(plain);
        assertThat(anchoredSunk).isNotEqualTo(anchoredOnly).isNotEqualTo(sunk);
    }

    @Test
    void theTokenNamesTheOrdering() {
        assertThat(SearchCursorCodec.DOC_SINK_TOKEN).isEqualTo("docSink=below-code");
    }

    @Test
    void theTokenIsNotConfusedWithAnotherBooleanDiscriminator() {
        RetrievalControls off = RetrievalControls.defaults();

        assertThat(SearchCursorCodec.fingerprint(QUERY, null, null, off.withDocSink(true)))
                .isNotEqualTo(SearchCursorCodec.fingerprint(QUERY, null, null, off.withSemanticGroupExpand(true)))
                .isNotEqualTo(SearchCursorCodec.fingerprint(QUERY, null, null, off.withIncludeMay(true)));
    }
}
