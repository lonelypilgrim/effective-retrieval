package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.QueryBound;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.TestScope;
import java.util.List;
import java.util.Set;
import org.apache.lucene.search.IndexSearcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 388 (T009, US1/US2): the text-scoring tier under the parent's filter clauses.
 *
 * <p>385 capped this tier at 341 issued tokens — 1,023 clauses — and documented 341 as "not bounded".
 * With two filter clauses the engine inlines those 1,023 beside them at rewrite and refuses 1,025.
 * The bound here is that refusal: the tier re-runs with the largest prefix the engine accepts, and
 * reports it under its own code beside 385's construction-cap record when both fired.
 */
class TextScoringFilteredCapIsolationTest {

    @AfterEach
    void restoreBounds() {
        QueryShapeBounds.enableAllForTest();
    }

    private static RetrievalControls twoFilters() {
        return DEFAULT_CONTROLS.withQueryFilters(FilteredClauseGrid.filters(2));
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
    void threeHundredFortyOneTokensWithTwoFiltersIsReCappedToThreeHundredForty() {
        LuceneArtifactSearch.BoundedCandidates result = search(FilteredClauseGrid.words(341), twoFilters());

        assertThat(result.results()).as("the tier still answers").isNotEmpty();
        assertThat(result.bounds()).containsExactly(QueryBound.capped(
                SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_FILTERED_CAPPED, 340, 1));
    }

    @Test
    void aThreeGlobPathFilterIsStillOneParentClause() {
        // The cell a per-glob count cannot fake: three globs in the path filter are ONE nested OR,
        // which the engine does not inline, so the answer is 340 — a count of five parent clauses
        // would predict 339. Measured in measurement/lucene-rewrite-cells.txt (nestedOrFilter).
        RetrievalControls threeGlobs = DEFAULT_CONTROLS.withQueryFilters(new QueryFilters(
                Set.of(), Set.of(), Set.of(), Set.of(), TestScope.PROD,
                Set.of("**/*.java", "**/*.kt", "**/*.xml")));
        LuceneArtifactSearch.BoundedCandidates result = search(FilteredClauseGrid.words(341), threeGlobs);

        assertThat(result.results()).isNotEmpty();
        assertThat(result.bounds()).containsExactly(QueryBound.capped(
                SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_FILTERED_CAPPED, 340, 1));
    }

    @Test
    void bothRecordsArePresentAndReconcileWhenTheConstructionCapAlsoFired() {
        LuceneArtifactSearch.BoundedCandidates result = search(FilteredClauseGrid.words(400), twoFilters());

        assertThat(result.bounds()).containsExactly(
                QueryBound.capped(SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED, 341, 59),
                QueryBound.capped(SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_FILTERED_CAPPED, 340, 1));
        // 340 + 59 + 1 = 400: the construction record keeps its own `retained`, the re-cap records what
        // it removed beyond that, and the sum is the issued count (C11).
        assertThat(340 + 59 + 1).isEqualTo(400);
    }

    @Test
    void theRetainedTokensAreTheIssuedOrderPrefixOfThreeHundredForty() throws Exception {
        String query = "OrderService " + FilteredClauseGrid.words(400);
        List<String> issued;
        LuceneArtifactSearch probe = FilteredClauseGrid.indexed();
        try {
            issued = List.copyOf(probe.issuedBm25Tokens(query));
        } finally {
            probe.close();
        }
        LuceneArtifactSearch.BoundedCandidates result = search(query, twoFilters());
        List<RankedResult> bm25 = result.results().stream()
                .filter(r -> r.matchPhase() == MatchPhase.BM25).toList();
        assertThat(bm25).isNotEmpty();
        assertThat(bm25.getFirst().matchedTokens()).containsExactlyElementsOf(issued.subList(0, 340));
        assertThat(bm25.getFirst().matchedTokens().getFirst()).isEqualTo("orderservice");
    }

    @Test
    void aQueryAcceptedAsBuiltCarriesNoReCapRecord() {
        // 342 tokens + one filter: the construction cap fires (1,023 clauses) and the engine accepts
        // 1,024 at rewrite. Byte-identical to HEAD; exactly the 385 record and nothing else.
        LuceneArtifactSearch.BoundedCandidates result = search(FilteredClauseGrid.words(342),
                DEFAULT_CONTROLS.withQueryFilters(FilteredClauseGrid.filters(1)));

        assertThat(result.bounds()).containsExactly(
                QueryBound.capped(SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED, 341, 1));
    }

    @Test
    void withoutThisBoundTheSameQueryThrowsAtThisSite() {
        assertThat(QueryShapeBounds.disableForTest(
                SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_FILTERED_CAPPED))
                .as("sabotage must be applied before its effect is asserted")
                .isTrue();

        assertThatExceptionOfType(IndexSearcher.TooManyClauses.class)
                .isThrownBy(() -> search(FilteredClauseGrid.words(341), twoFilters()))
                .satisfies(ex -> assertThat(ex.getStackTrace()).anySatisfy(frame ->
                        assertThat(frame.getMethodName()).isEqualTo("bm25Matches")));

        assertThat(QueryShapeBounds.isEnabled(SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED))
                .as("disabling this bound must not disable its siblings")
                .isTrue();
    }
}
