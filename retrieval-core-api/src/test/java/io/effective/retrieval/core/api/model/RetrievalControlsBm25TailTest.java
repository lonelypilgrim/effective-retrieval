package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 508 (FR-001, plan D6): {@code bm25Tail} is the 34th and last record component. It defaults to
 * {@code false} on the record and on the back-compatible constructor at feature 506's canonical signature,
 * which every existing positional call site uses, and its wither changes nothing else.
 */
class RetrievalControlsBm25TailTest {

    @Test
    void theRecordDefaultIsFalse() {
        assertThat(RetrievalControls.defaults().bm25Tail()).isFalse();
    }

    @Test
    void bm25TailIsTheLastRecordComponent() {
        var components = RetrievalControls.class.getRecordComponents();
        assertThat(components).hasSize(34);
        assertThat(components[32].getName()).isEqualTo("docSink");
        assertThat(components[33].getName()).isEqualTo("bm25Tail");
        assertThat(components[33].getType()).isEqualTo(boolean.class);
    }

    @Test
    void theBackCompatibleConstructorAtThe506SignatureDefaultsBm25TailToFalse() {
        RetrievalControls built = new RetrievalControls(0.3, 7, 2048, 5, 6, 150, false,
                Set.of("calls"), Set.of("java.class"), DetailLevel.FULL, QueryFilters.empty(),
                true, true, true, Confidence.INFERRED, Set.of(MatchPhase.BM25), true, true, false, true,
                true, true, "trailing", "alphabetical", true, true, "reserved", true, "verbatim", true,
                GroupBy.FILE, true, true);

        assertThat(built.bm25Tail()).isFalse();
        assertThat(built.docSink()).isTrue();
        assertThat(built.includeImportOnly()).isTrue();
    }

    @Test
    void theCanonicalConstructorCarriesBm25Tail() {
        RetrievalControls built = new RetrievalControls(0.3, 7, 2048, 5, 6, 150, false,
                Set.of(), Set.of(), DetailLevel.FULL, QueryFilters.empty(),
                false, false, false, null, Set.of(), false, false, true, false,
                false, false, null, null, false, false, null, false, null, false,
                GroupBy.NONE, false, false, true);

        assertThat(built.bm25Tail()).isTrue();
        assertThat(built.docSink()).isFalse();
    }

    @Test
    void withBm25TailTogglesOnlyThatComponent() {
        RetrievalControls before = RetrievalControls.defaults().withMaxResults(9).withSubjectAnchor(true)
                .withIncludeImportOnly(true).withDocSink(true);

        RetrievalControls after = before.withBm25Tail(true);

        assertThat(after.bm25Tail()).isTrue();
        assertThat(before.bm25Tail()).isFalse();
        assertThat(after.withBm25Tail(false)).isEqualTo(before);
    }
}
