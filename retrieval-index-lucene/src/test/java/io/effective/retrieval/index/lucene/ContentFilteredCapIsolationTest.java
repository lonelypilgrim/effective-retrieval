package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import io.effective.retrieval.core.api.model.QueryBound;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import org.apache.lucene.search.IndexSearcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 388 (T011): the structured-content tier under one parent filter clause.
 *
 * <p>385 caps this builder at 1,024 — the whole ceiling — so any parent clause refuses it at rewrite.
 * At HEAD the probe refuses first on the same input (finding 7); once the probe is bounded, this is
 * the next site. The assertions name this tier's code and, under sabotage, this tier's frame, so a
 * test that passed because the probe's bound held would not pass here.
 */
class ContentFilteredCapIsolationTest {

    @AfterEach
    void restoreBounds() {
        QueryShapeBounds.enableAllForTest();
    }

    private static final RetrievalControls ONE_FILTER =
            DEFAULT_CONTROLS.withQueryFilters(FilteredClauseGrid.filters(1));

    private static LuceneArtifactSearch.BoundedCandidates search(String query) {
        LuceneArtifactSearch search = FilteredClauseGrid.indexed();
        try {
            return search.searchCandidatesWithBounds(query, null, null, ONE_FILTER);
        } finally {
            search.close();
        }
    }

    @Test
    void theContentTierReCapsByOneUnderOneFilterAndKeepsTheConstructionRecord() {
        LuceneArtifactSearch.BoundedCandidates result = search(FilteredClauseGrid.words(1_200));

        assertThat(result.bounds()).contains(
                QueryBound.capped(SearchDiagnosticCodes.QUERY_BOUND_CONTENT_TOKENS_CAPPED, 1_024, 176),
                QueryBound.capped(SearchDiagnosticCodes.QUERY_BOUND_CONTENT_FILTERED_CAPPED, 1_023, 1));
        assertThat(1_023 + 1 + 176).isEqualTo(1_200);
    }

    @Test
    void withoutThisBoundTheSameQueryThrowsAtThisSiteWhileTheProbeStaysBounded() {
        assertThat(QueryShapeBounds.disableForTest(
                SearchDiagnosticCodes.QUERY_BOUND_CONTENT_FILTERED_CAPPED)).isTrue();

        assertThatExceptionOfType(IndexSearcher.TooManyClauses.class)
                .isThrownBy(() -> search(FilteredClauseGrid.words(1_200)))
                .satisfies(ex -> assertThat(ex.getStackTrace()).anySatisfy(frame ->
                        assertThat(frame.getMethodName()).isEqualTo("contentMatches")));

        // FR-009: the sabotage is site-specific. The probe's re-cap stayed on — which is why the
        // throw reached THIS frame rather than probeMatches — and so did the text tier's.
        assertThat(QueryShapeBounds.isEnabled(SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_FILTERED_CAPPED))
                .as("disabling this bound must not disable its siblings").isTrue();
        assertThat(QueryShapeBounds.isEnabled(SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_FILTERED_CAPPED))
                .isTrue();
    }
}
