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
 * Feature 388 (T010): the domain-core probe under parent filter clauses.
 *
 * <p>385 caps this builder at 1,020 domain-core wildcards beside its four fixed clauses — exactly the
 * ceiling. Before feature 497 the wildcards were flat {@code SHOULD} clauses that rewrite inlined
 * beside the parent's filters, so ANY parent clause refused it (finding 7; base capture cells
 * {@code t1200-f1-*} and {@code t1200-f0-mon}). Since 497 they are one nested conjunction that rewrite
 * does not inline, and the refusal is the engine's leaf count, which admits ceiling + 1 leaves: one
 * parent clause fits, a second refuses, and the re-cap keeps 1,019.
 */
class DomainCoreFilteredCapIsolationTest {

    @AfterEach
    void restoreBounds() {
        QueryShapeBounds.enableAllForTest();
    }

    private static final RetrievalControls ONE_FILTER =
            DEFAULT_CONTROLS.withQueryFilters(FilteredClauseGrid.filters(1));
    private static final RetrievalControls TWO_FILTERS =
            DEFAULT_CONTROLS.withQueryFilters(FilteredClauseGrid.filters(2));

    private static LuceneArtifactSearch.BoundedCandidates search(String query) {
        return search(query, TWO_FILTERS);
    }

    private static LuceneArtifactSearch.BoundedCandidates search(String query, RetrievalControls controls) {
        LuceneArtifactSearch search = FilteredClauseGrid.indexed();
        try {
            return search.searchCandidatesWithBounds(query, null, null, controls);
        } finally {
            search.close();
        }
    }

    @Test
    void underOneFilterTheNestedConjunctionFitsAndOnlyTheConstructionRecordRemains() {
        // Feature 497 moved this cell: the leaf count admits 4 + 1,020 + 1 = 1,025 = ceiling + 1.
        LuceneArtifactSearch.BoundedCandidates result = search(FilteredClauseGrid.words(1_200), ONE_FILTER);

        assertThat(result.bounds()).contains(
                QueryBound.capped(SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_TOKENS_CAPPED, 1_020, 180));
        assertThat(result.bounds()).noneMatch(b ->
                b.reason().equals(SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_FILTERED_CAPPED));
        assertThat(result.results()).as("the search still answers").isNotEmpty();
    }

    @Test
    void theProbeReCapsByOneUnderTwoFiltersAndKeepsTheConstructionRecord() {
        LuceneArtifactSearch.BoundedCandidates result = search(FilteredClauseGrid.words(1_200));

        assertThat(result.bounds()).contains(
                QueryBound.capped(SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_TOKENS_CAPPED, 1_020, 180),
                QueryBound.capped(SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_FILTERED_CAPPED, 1_019, 1));
        // Reconciliation over this site's two records: 1,019 + 1 + 180 = 1,200 issued domain-core tokens.
        assertThat(1_019 + 1 + 180).isEqualTo(1_200);
        assertThat(result.results()).as("the search still answers").isNotEmpty();
    }

    @Test
    void withoutThisBoundTheSameQueryThrowsAtThisSite() {
        assertThat(QueryShapeBounds.disableForTest(
                SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_FILTERED_CAPPED)).isTrue();

        assertThatExceptionOfType(IndexSearcher.TooManyClauses.class)
                .isThrownBy(() -> search(FilteredClauseGrid.words(1_200)))
                .satisfies(ex -> assertThat(ex.getStackTrace()).anySatisfy(frame ->
                        assertThat(frame.getMethodName()).isEqualTo("probeMatches")));

        assertThat(QueryShapeBounds.isEnabled(SearchDiagnosticCodes.QUERY_BOUND_CONTENT_FILTERED_CAPPED))
                .isTrue();
    }
}
