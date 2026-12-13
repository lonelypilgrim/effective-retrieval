package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.QueryBound;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import java.util.List;
import org.apache.lucene.search.IndexSearcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 385 (T016/T016a/T017, SC-007): the text-scoring fan-out bound — the site that carries 103
 * of the 134 measured failures, and the one ROADMAP #278 does not name.
 *
 * <p>The tier issues three clauses per issued token, so it reaches the engine's 1,024-clause ceiling
 * at 342 issued tokens. This is the only bounded site whose unit is countable, so it is the only one
 * with a real boundary test; the contains tier's failure is compile effort and is pinned at its two
 * measured poles instead.
 */
class TextScoringFanOutBoundTest {

    @AfterEach
    void restoreBounds() {
        QueryShapeBounds.enableAllForTest();
    }

    private static LuceneArtifactSearch indexed() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService listAll customers aaaa aaab",
                        "src/main/java/com/example/OrderService.java")), "generation-385");
        return search;
    }

    /**
     * A query whose issued-token count is exactly {@code tokens}.
     *
     * <p>Purely alphabetic lowercase words, no digits and no case boundary. The first draft of this
     * generator used {@code alphatok0..N} and issued <b>673</b> tokens for 341 words, because the
     * letter/digit boundary is a split point and the expansion is issued alongside the original. The
     * guard test below is what caught that: without it, both boundary tests would have passed while
     * measuring a quantity neither of them named.
     */
    private static String queryWithIssuedTokens(int tokens) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < tokens; i++) {
            if (i > 0) {
                b.append(' ');
            }
            b.append(word(i));
        }
        return b.toString();
    }

    /** {@code i} as a four-letter lowercase word: no digit, no case boundary, nothing to split on. */
    private static String word(int i) {
        char[] out = new char[4];
        int n = i;
        for (int p = 3; p >= 0; p--) {
            out[p] = (char) ('a' + (n % 26));
            n /= 26;
        }
        return new String(out);
    }

    private static int issuedCount(String query) throws Exception {
        LuceneArtifactSearch search = indexed();
        try {
            return search.issuedBm25Tokens(query).size();
        } finally {
            search.close();
        }
    }

    private static LuceneArtifactSearch.BoundedCandidates search(String query) {
        LuceneArtifactSearch search = indexed();
        try {
            return search.searchCandidatesWithBounds(query, null, null, DEFAULT_CONTROLS);
        } finally {
            search.close();
        }
    }

    @Test
    void theFixtureQueryIssuesExactlyTheTokenCountItClaims() throws Exception {
        // Guards the two boundary tests below. If the analyzer ever expands these terms, the "342
        // tokens" query would issue some other number and the boundary tests would pass while
        // measuring the wrong quantity — the shape in which a boundary test quietly stops being one.
        assertThat(issuedCount(queryWithIssuedTokens(341))).isEqualTo(341);
        assertThat(issuedCount(queryWithIssuedTokens(342))).isEqualTo(342);
    }

    @Test
    void theLargestFittingTokenCountIsNotBounded() {
        int budget = QueryShapeBounds.maxIssuedTokens();
        assertThat(budget).isEqualTo(341);
        assertThat(search(queryWithIssuedTokens(budget)).bounds()).isEmpty();
    }

    @Test
    void oneMoreTokenIsBoundedWithExactCounts() {
        int budget = QueryShapeBounds.maxIssuedTokens();
        LuceneArtifactSearch.BoundedCandidates result = search(queryWithIssuedTokens(budget + 1));

        assertThat(result.bounds()).hasSize(1);
        QueryBound bound = result.bounds().getFirst();
        assertThat(bound.reason())
                .isEqualTo(SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED);
        assertThat(bound.retained()).isEqualTo(budget);
        assertThat(bound.dropped()).isEqualTo(1);
        assertThat(bound.minimumMatchingNameLength()).isNull();
    }

    @Test
    void theRetainedTokensAreTheIssuedOrderPrefixNotAnArbitrarySubset() throws Exception {
        // FR-011/C5, and the reason this test exists separately from the counts above. Issued tokens
        // come from a LinkedHashSet, and a count-only assertion passes just as happily under
        // non-deterministic retention — on the site that recovers 103 of the 134 queries. So the
        // actual retained SEQUENCE is asserted, read back from the row's matchedTokens.
        int budget = QueryShapeBounds.maxIssuedTokens();
        String query = "OrderService " + queryWithIssuedTokens(budget + 50);
        List<String> issued;
        LuceneArtifactSearch probe = indexed();
        try {
            issued = List.copyOf(probe.issuedBm25Tokens(query));
        } finally {
            probe.close();
        }
        assertThat(issued).as("the query must actually exceed the budget").hasSizeGreaterThan(budget);

        LuceneArtifactSearch.BoundedCandidates result = search(query);
        List<RankedResult> bm25 = result.results().stream()
                .filter(r -> r.matchPhase() == MatchPhase.BM25).toList();
        assertThat(bm25).as("the fan-out must still return rows once bounded").isNotEmpty();

        List<String> retained = bm25.getFirst().matchedTokens();
        // Order-sensitive equality against the issued prefix. A retention that kept the right NUMBER
        // of tokens in a different order — the set-iteration accident this requirement exists to
        // forbid — fails here and passes every count-based assertion in this class.
        assertThat(retained).containsExactlyElementsOf(issued.subList(0, budget));
        // Spot-checks with concrete values, so a reader can see what the prefix actually is rather
        // than only that it equals another expression.
        assertThat(retained.getFirst())
                .as("the prefix starts where the query starts")
                .isEqualTo("orderservice");
        assertThat(retained.getLast()).isEqualTo(issued.get(budget - 1));
        assertThat(retained).hasSize(budget).doesNotHaveDuplicates();
        assertThat(retained).doesNotContain(issued.get(budget));
    }

    @Test
    void withoutTheBoundTheSameQueryStillThrows() {
        assertThat(QueryShapeBounds.disableForTest(
                SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED))
                .as("sabotage must be applied before its effect can be asserted")
                .isTrue();

        assertThatExceptionOfType(IndexSearcher.TooManyClauses.class)
                .isThrownBy(() -> search(queryWithIssuedTokens(QueryShapeBounds.maxIssuedTokens() + 1)));

        assertThat(QueryShapeBounds.isEnabled(
                SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED))
                .as("disabling this bound must not disable its siblings")
                .isTrue();
    }
}
