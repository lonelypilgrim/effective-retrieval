package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 508 (FR-005, plan D5): {@code bm25Tail} folds into the cursor fingerprint under the backward-compat
 * rule every discriminator follows: off adds nothing, and only {@code true} diverges. The read model passes
 * {@code true} only when the tail added a row. That control-off fingerprints are the pre-feature ones is also
 * pinned end to end by {@code Bm25TailMergeBaseBytesTest}, whose cursors are part of the captured responses.
 */
class SearchCursorCodecBm25TailTest {

    private static final String QUERY = "submit refund";

    @Test
    void offAddsNoDiscriminator() {
        RetrievalControls off = RetrievalControls.defaults();

        assertThat(SearchCursorCodec.fingerprint(QUERY, null, null, off.withBm25Tail(false)))
                .isEqualTo(SearchCursorCodec.fingerprint(QUERY, null, null, off));
    }

    @Test
    void onProducesADistinctFingerprintAloneAndBesideTheDocSinkToken() {
        RetrievalControls off = RetrievalControls.defaults();

        String plain = SearchCursorCodec.fingerprint(QUERY, null, null, off);
        String tail = SearchCursorCodec.fingerprint(QUERY, null, null, off.withBm25Tail(true));
        String sunk = SearchCursorCodec.fingerprint(QUERY, null, null, off.withDocSink(true));
        String both = SearchCursorCodec.fingerprint(QUERY, null, null, off.withDocSink(true).withBm25Tail(true));

        assertThat(tail).isNotEqualTo(plain).isNotEqualTo(sunk);
        assertThat(both).isNotEqualTo(sunk).isNotEqualTo(tail);
    }

    @Test
    void theTokenIsNotConfusedWithAnotherBooleanDiscriminator() {
        RetrievalControls off = RetrievalControls.defaults();

        assertThat(SearchCursorCodec.fingerprint(QUERY, null, null, off.withBm25Tail(true)))
                .isNotEqualTo(SearchCursorCodec.fingerprint(QUERY, null, null, off.withSemanticGroupExpand(true)))
                .isNotEqualTo(SearchCursorCodec.fingerprint(QUERY, null, null, off.withIncludeMay(true)));
    }

    @Test
    void theTokenNamesTheOutcome() {
        assertThat(SearchCursorCodec.BM25_TAIL_TOKEN).isEqualTo("bm25Tail=appended");
    }
}
