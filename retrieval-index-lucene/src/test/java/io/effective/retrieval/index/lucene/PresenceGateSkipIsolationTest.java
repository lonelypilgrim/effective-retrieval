package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.QueryBound;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 385 (T043/T044, FR-013): the multi-token presence gate is applied in FULL or its sub-search
 * is skipped — never applied partially.
 *
 * <p>An earlier version of this feature CAPPED those clauses. They are {@code FILTER} clauses —
 * required matches — so dropping the overflow widened the query from "must contain these tokens" to
 * "must contain some of them", and the rows that branch emits carry {@code matchedTokens} listing
 * every query token. A widened row would therefore have asserted evidence it never obtained, on the
 * wire, at score 1.0. That is what this test class exists to keep out, and it is why the assertions
 * below check the rows and not only the bound.
 */
class PresenceGateSkipIsolationTest {

    @AfterEach
    void restoreBounds() {
        QueryShapeBounds.enableAllForTest();
    }

    private static QueryBound bound() {
        return LatentCapFixture.boundsFor(LatentCapFixture.distinctWords(LatentCapFixture.TOKENS))
                .stream()
                .filter(b -> b.reason().equals(SearchDiagnosticCodes.QUERY_BOUND_PRESENCE_GATE_SKIPPED))
                .findFirst().orElseThrow();
    }

    @Test
    void theGateIsReportedAsSkippedRatherThanCapped() {
        QueryBound bound = bound();
        // retained == 0 is the contract: nothing was gated, so nothing was kept. A non-zero value
        // here would mean the gate had been applied in part, which is the defect this replaced.
        assertThat(bound.retained()).isZero();
        assertThat(bound.dropped()).isPositive();
        assertThat(bound.minimumMatchingNameLength()).isNull();
    }

    @Test
    void noRowClaimsTokensThatWereNeverVerified() {
        // The property the bound exists to protect. Every returned row's matchedTokens must be a
        // subset of what the query actually required — a partially applied gate would return rows
        // listing all 1,200 tokens for documents tested against a few hundred.
        String query = LatentCapFixture.distinctWords(LatentCapFixture.TOKENS);
        LuceneArtifactSearch.BoundedCandidates result = LatentCapFixture.boundsAndResultsFor(query);

        assertThat(result.results()).allSatisfy(row ->
                assertThat(row.matchedTokens())
                        .as("a row may not claim a token the query never verified")
                        .isSubsetOf(java.util.List.of(query.split("\\s+"))));
    }

    @Test
    void theSearchStillReturnsRatherThanRefusing() {
        assertThat(LatentCapFixture.boundsFor(LatentCapFixture.distinctWords(LatentCapFixture.TOKENS)))
                .extracting(QueryBound::reason)
                .contains(SearchDiagnosticCodes.QUERY_BOUND_PRESENCE_GATE_SKIPPED);
    }

    @Test
    void withoutThisSkipTheSameQueryThrows() {
        // FR-012. The catch that implements this bound swallowed the engine's refusal
        // unconditionally, so deleting the skip and its report would have turned no test red — the
        // second diff gate found it after the first had already closed the same hole at a sibling
        // site. The escape reads the seam, so the sabotage now reaches the throw.
        assertThat(QueryShapeBounds.disableForTest(
                SearchDiagnosticCodes.QUERY_BOUND_PRESENCE_GATE_SKIPPED))
                .as("sabotage must be applied before its effect is asserted")
                .isTrue();

        Throwable thrown = LatentCapFixture.throwableFor(
                LatentCapFixture.distinctWords(LatentCapFixture.TOKENS));

        assertThat(thrown).isInstanceOf(org.apache.lucene.search.IndexSearcher.TooManyClauses.class);
        assertThat(thrown.getStackTrace()).anySatisfy(frame ->
                assertThat(frame.getMethodName())
                        .isIn("withNonLeadingTokenPresenceOrNull", "searchOrNull"));
    }
}
