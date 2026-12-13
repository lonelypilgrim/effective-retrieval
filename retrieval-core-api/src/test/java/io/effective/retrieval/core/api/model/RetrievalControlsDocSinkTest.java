package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 506 (FR-001, plan D5): {@code docSink} is the 33rd and last record component. It defaults to
 * {@code false} on the record and on the back-compatible constructor at feature 490's canonical signature,
 * which every existing positional call site uses, and its wither changes nothing else.
 */
class RetrievalControlsDocSinkTest {

    @Test
    void theRecordDefaultIsFalse() {
        assertThat(RetrievalControls.defaults().docSink()).isFalse();
    }

    @Test
    void docSinkFollowsIncludeImportOnly() {
        var components = RetrievalControls.class.getRecordComponents();
        // Feature 508 appended bm25Tail after docSink (34 components; RetrievalControlsBm25TailTest).
        assertThat(components).hasSize(34);
        assertThat(components[31].getName()).isEqualTo("includeImportOnly");
        assertThat(components[32].getName()).isEqualTo("docSink");
        assertThat(components[32].getType()).isEqualTo(boolean.class);
    }

    @Test
    void theBackCompatibleConstructorAtThe490SignatureDefaultsDocSinkToFalse() {
        RetrievalControls built = new RetrievalControls(0.3, 7, 2048, 5, 6, 150, false,
                Set.of("calls"), Set.of("java.class"), DetailLevel.FULL, QueryFilters.empty(),
                true, true, true, Confidence.INFERRED, Set.of(MatchPhase.BM25), true, true, false, true,
                true, true, "trailing", "alphabetical", true, true, "reserved", true, "verbatim", true,
                GroupBy.FILE, true);

        assertThat(built.docSink()).isFalse();
        assertThat(built.includeImportOnly()).isTrue();
        assertThat(built.groupBy()).isEqualTo(GroupBy.FILE);
    }

    @Test
    void theCanonicalConstructorCarriesDocSink() {
        RetrievalControls built = new RetrievalControls(0.3, 7, 2048, 5, 6, 150, false,
                Set.of(), Set.of(), DetailLevel.FULL, QueryFilters.empty(),
                false, false, false, null, Set.of(), false, false, true, false,
                false, false, null, null, false, false, null, false, null, false,
                GroupBy.NONE, false, true);

        assertThat(built.docSink()).isTrue();
    }

    @Test
    void withDocSinkTogglesOnlyThatComponent() {
        RetrievalControls before = RetrievalControls.defaults().withMaxResults(9).withSubjectAnchor(true)
                .withIncludeImportOnly(true).withGroupBy(GroupBy.FILE);

        RetrievalControls after = before.withDocSink(true);

        assertThat(after.docSink()).isTrue();
        assertThat(before.docSink()).isFalse();
        assertThat(after.withDocSink(false)).isEqualTo(before);
    }
}
