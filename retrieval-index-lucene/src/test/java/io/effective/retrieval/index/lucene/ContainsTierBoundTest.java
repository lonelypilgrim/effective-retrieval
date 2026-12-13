package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.QueryBound;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import java.util.List;
import org.apache.lucene.util.automaton.TooComplexToDeterminizeException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 385 (T013/T013a/T014/T015, FR-006, SC-004): the contains-tier bound, asserted at the two
 * MEASURED poles rather than at a threshold.
 *
 * <p>The poles are the point. A character-length rule — "skip the contains tier above N characters" —
 * satisfies "315 identical characters no longer throws" for any N below 315, and satisfies "the
 * archived reproductions no longer throw" for any N below 20,332. It fails only against the other
 * pole: 6,166 characters of prose that compile perfectly well today and must stay unbounded. Testing
 * one pole without the other leaves the requirement stated and unenforced.
 */
class ContainsTierBoundTest {

    /**
     * 315 identical characters: the shortest measured determinization failure. Repetition, not
     * length, is what makes it expensive — which is why the sibling case below is twenty times longer
     * and cheap.
     */
    private static final String PATHOLOGICAL_315 = "a".repeat(315);

    /** One character shorter — the same shape, and it compiles. The bound must not fire here. */
    private static final String PATHOLOGICAL_314 = "a".repeat(314);

    private static final String PROSE_UNIT =
            "NullPointerException thrown when the OrderService listAll method resolves a customer "
            + "record whose billing address is absent. The stack trace shows AbstractOrderRepository "
            + "findByCustomerId at line 214 delegating into JdbcTemplate queryForObject, and the "
            + "mapper then dereferences getBillingAddress without a null check. Steps to reproduce: "
            + "create a customer with no address, call GET /orders?customerId=42, observe the 500. "
            + "Expected a 200 with an empty billing block. Environment: Spring Boot 3.2, Postgres 15. ";

    @AfterEach
    void restoreBounds() {
        QueryShapeBounds.enableAllForTest();
    }

    private static LuceneArtifactSearch indexed() {
        List<Artifact> corpus = List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService listAll customers",
                        "src/main/java/com/example/OrderService.java"));
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(corpus, "generation-385");
        return search;
    }

    private static LuceneArtifactSearch.BoundedCandidates search(String query) {
        LuceneArtifactSearch search = indexed();
        try {
            return search.searchCandidatesWithBounds(query, null, null, DEFAULT_CONTROLS);
        } finally {
            search.close();
        }
    }

    private static String prose(int characters) {
        StringBuilder b = new StringBuilder();
        while (b.length() < characters) {
            b.append(PROSE_UNIT);
        }
        return b.substring(0, characters);
    }

    @Test
    void theShortestMeasuredFailureIsBoundedAndReportsBothClausesDropped() {
        LuceneArtifactSearch.BoundedCandidates result = search(PATHOLOGICAL_315);

        // TWO bounds, and the second one is a finding rather than noise: this query is a single
        // 315-character token, so the probe's per-token domain-core wildcard compiles the SAME
        // pathological automaton the whole-query contains tier does. The failure census could not see
        // that site, because the contains tier always reached the refusal first.
        assertThat(result.bounds()).extracting(QueryBound::reason).containsExactly(
                SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED,
                SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_TOKENS_CAPPED);
        QueryBound domainCore = result.bounds().get(1);
        assertThat(domainCore.retained()).isZero();
        assertThat(domainCore.dropped()).isEqualTo(1);
        assertThat(domainCore.minimumMatchingNameLength())
                .as("only the contains tier carries a minimum matching name length")
                .isNull();
        QueryBound bound = result.bounds().getFirst();
        assertThat(bound.reason()).isEqualTo(SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED);
        // FR-011: the tier is skipped WHOLE. "Is bounded" alone is satisfied by omitting one of the
        // two clauses and leaving the other to throw on the same input, so the pair is pinned.
        assertThat(bound.retained()).isZero();
        assertThat(bound.dropped()).isEqualTo(2);
        assertThat(bound.minimumMatchingNameLength())
                .as("the tier is skipped, not proven empty: a match needed a name this long")
                .isEqualTo(315);
    }

    @Test
    void oneCharacterShorterIsNotBounded() {
        LuceneArtifactSearch.BoundedCandidates result = search(PATHOLOGICAL_314);
        assertThat(result.bounds()).isEmpty();
    }

    @Test
    void sixThousandCharactersOfCheapProseAreNotBounded() {
        // The pole a character-length rule fails. This query is nineteen times longer than the one
        // above and compiles fine, because determinization effort depends on the text, not its size.
        LuceneArtifactSearch.BoundedCandidates result = search(prose(6166));

        assertThat(result.bounds())
                .as("a bound firing here would be derived from length, which FR-006 forbids")
                .isEmpty();
        assertThat(result.results())
                .as("and it must still answer: this is a query that works today")
                .isNotEmpty();
    }

    @Test
    void aQueryThatCompilesAlsoSearches() {
        // C1/T014: the catch is placed around the WildcardQuery CONSTRUCTOR, because that is the frame
        // the failure was measured in. Wrapping rewrite or search instead would be a silent no-op that
        // every other test in this class would still pass. This asserts the frame directly: nothing is
        // deferred past construction, so catching there is sufficient and not merely necessary.
        for (int length : List.of(100, 200, 300, 314)) {
            LuceneArtifactSearch.BoundedCandidates result = search("a".repeat(length));
            assertThat(result.bounds()).as("length %d must compile and search unbounded", length).isEmpty();
        }
    }

    @Test
    void withoutTheBoundTheSameQueryStillThrows() {
        // FR-012. The sabotage disables ONLY this bound and asserts that the request took effect —
        // a mistyped or unapplied sabotage returns false here rather than looking like a guard that
        // held, which is the failure mode that hit four sabotages on the previous feature.
        assertThat(QueryShapeBounds.disableForTest(
                SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED))
                .as("sabotage must be applied before its effect can be asserted")
                .isTrue();

        assertThatExceptionOfType(TooComplexToDeterminizeException.class)
                .isThrownBy(() -> search(PATHOLOGICAL_315));

        // And the sibling bound is untouched, so this test cannot pass because everything was off.
        assertThat(QueryShapeBounds.isEnabled(
                SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED)).isTrue();
    }
}
