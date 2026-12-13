package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.QueryBound;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 385 (FR-012, SC-005): the containing-type join is skipped WHOLE, and says so under its own
 * code.
 *
 * <p>It shared {@code query_bound.probe_terms_skipped} with skipped probe terms until review pointed
 * out the two are different losses: one counts terms not built, the other says an entire retrieval
 * tier produced nothing — and because the same-reason merge keeps the larger drop, a term count could
 * hide the tier. The second diff gate then found that the split code was produced and never asserted,
 * so catalog membership was standing in for a live report. Both are closed here.
 */
class JoinSkipIsolationTest {

    /** Two tokens, so the join runs; the leading one cannot be compiled into its MUST wildcard. */
    private static final String QUERY = "a".repeat(315) + " orderservice";

    @AfterEach
    void restoreBounds() {
        QueryShapeBounds.enableAllForTest();
    }

    private static LuceneArtifactSearch indexed() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService listAll customers",
                        "src/main/java/com/example/OrderService.java")), "generation-385");
        return search;
    }

    private static List<QueryBound> bounds() {
        LuceneArtifactSearch search = indexed();
        try {
            return search.searchCandidatesWithBounds(QUERY, null, null, DEFAULT_CONTROLS).bounds();
        } finally {
            search.close();
        }
    }

    @Test
    void theSkippedJoinIsReportedUnderItsOwnCodeWithExactCounts() {
        QueryBound bound = bounds().stream()
                .filter(b -> b.reason().equals(SearchDiagnosticCodes.QUERY_BOUND_JOIN_SKIPPED))
                .findFirst().orElseThrow();

        // A whole tier, so retained is zero and exactly one thing was lost. Asserting the pair is
        // what makes this a live report rather than a code that merely exists in the catalog.
        assertThat(bound.retained()).isZero();
        assertThat(bound.dropped()).isEqualTo(1);
        assertThat(bound.minimumMatchingNameLength()).isNull();
    }

    @Test
    void theJoinCodeIsDistinctFromTheProbeTermCode() {
        // The reason the split exists: both fire on this query, and collapsing them would let the
        // term count stand in for a vanished tier.
        assertThat(bounds()).extracting(QueryBound::reason)
                .contains(SearchDiagnosticCodes.QUERY_BOUND_JOIN_SKIPPED,
                        SearchDiagnosticCodes.QUERY_BOUND_PROBE_TERMS_SKIPPED);
    }

    @Test
    void withoutThisSkipTheJoinThrows() {
        assertThat(QueryShapeBounds.disableForTest(SearchDiagnosticCodes.QUERY_BOUND_JOIN_SKIPPED))
                .as("sabotage must be applied before its effect is asserted")
                .isTrue();

        LuceneArtifactSearch search = indexed();
        Throwable thrown;
        try {
            search.searchCandidatesWithBounds(QUERY, null, null, DEFAULT_CONTROLS);
            thrown = null;
        } catch (Throwable ex) {
            thrown = ex;
        } finally {
            search.close();
        }

        assertThat(thrown)
                .isInstanceOf(org.apache.lucene.util.automaton.TooComplexToDeterminizeException.class);
        assertThat(thrown.getStackTrace()).anySatisfy(frame ->
                assertThat(frame.getMethodName()).isEqualTo("containingTypeJoin"));
        assertThat(QueryShapeBounds.isEnabled(SearchDiagnosticCodes.QUERY_BOUND_PROBE_TERMS_SKIPPED))
                .as("the sibling bound stayed on, so this throw belongs to the join")
                .isTrue();
    }
}
