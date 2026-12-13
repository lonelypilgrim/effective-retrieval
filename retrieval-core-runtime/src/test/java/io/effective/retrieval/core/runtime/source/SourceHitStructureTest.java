package io.effective.retrieval.core.runtime.source;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 105 US2 (FR-009): a source hit is structurally distinct from a ranked typed result — it carries
 * NO ranking score, NO confidence band, and NO artifact/link id — so lexical recall can never be merged into
 * or confused with a typed ranking tier. Enforced at the TYPE level, not just by tool separation.
 */
class SourceHitStructureTest {

    @Test
    void sourceHitExposesOnlyLexicalEvidenceFieldsAndNoRankingSignal() {
        List<String> components = Arrays.stream(SourceHit.class.getRecordComponents())
                .map(RecordComponent::getName)
                .toList();

        assertThat(components).containsExactly("path", "line", "column", "snippet");
        assertThat(components).doesNotContain("score", "confidence", "rank", "artifactId", "linkId", "id");
    }

    @Test
    void sourceSearchResultCarriesNoRankingTier() {
        List<String> components = Arrays.stream(SourceSearchResult.class.getRecordComponents())
                .map(RecordComponent::getName)
                .toList();

        // Feature 083: + nullable pageInfo (bounded-collection envelope). It carries NO ranking score/
        // confidence — the subordination invariant is preserved.
        assertThat(components).containsExactly(
                "hits", "total", "returned", "hasMore", "followupHandles", "diagnostics", "pageInfo");
        assertThat(components).doesNotContain("responseConfidence", "ranking", "score");
    }
}
