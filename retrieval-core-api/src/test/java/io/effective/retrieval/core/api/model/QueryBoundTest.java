package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

/**
 * Feature 385 (T005, FR-004/C4): the states {@link QueryBound} must make unrepresentable.
 *
 * <p>Each case here is a way a bound report could lie. They are asserted at construction rather than
 * at a serialization boundary because a value that can be built wrong will eventually be built wrong
 * somewhere no test is looking.
 */
class QueryBoundTest {

    @Test
    void aBoundThatDroppedNothingCannotBeConstructed() {
        // The load-bearing one. `dropped == 0` would let a bounds list be non-empty on a query
        // nothing happened to, which is exactly how the byte-identity control's "no bound fired"
        // half could pass while being false.
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new QueryBound(
                        SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED, 341, 0, null))
                .withMessageContaining("did not fire");
    }

    @Test
    void anUnknownReasonCannotBeConstructed() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new QueryBound("query_bound.invented_by_a_caller", 1, 1, null))
                .withMessageContaining("unknown query bound reason");
        // A near-miss on a real code must fail too: a typo that silently became a valid-looking
        // reason would put an unroutable string on an agent's envelope.
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new QueryBound("query_bound.text_scoring_tokens_cap", 1, 1, null));
    }

    @Test
    void negativeRetainedCannotBeConstructed() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new QueryBound(
                        SearchDiagnosticCodes.QUERY_BOUND_CONTENT_TOKENS_CAPPED, -1, 4, null))
                .withMessageContaining("retained");
    }

    @Test
    void minimumMatchingNameLengthIsRequiredForTheContainsTierAndRejectedForEveryOtherReason() {
        // Both directions. Checking only one leaves the predicate half-asserted, and a one-way check
        // is a defect class this board has shipped before.
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new QueryBound(
                        SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED, 0, 2, null))
                .withMessageContaining("is required");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new QueryBound(
                        SearchDiagnosticCodes.QUERY_BOUND_PRESENCE_GATE_SKIPPED, 10, 3, 4000))
                .withMessageContaining("only meaningful for");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new QueryBound(
                        SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED, 0, 2, 0));
    }

    @Test
    void theContainsTierFactoryAlwaysReportsBothClausesDropped() {
        // FR-011: the contains tier is skipped whole. "Is bounded" alone would be satisfied by
        // omitting one of the two clauses and leaving the other to throw, so the pair is pinned.
        QueryBound bound = QueryBound.containsTierSkipped(20332);
        assertThat(bound.reason()).isEqualTo(SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED);
        assertThat(bound.retained()).isZero();
        assertThat(bound.dropped()).isEqualTo(2);
        assertThat(bound.minimumMatchingNameLength()).isEqualTo(20332);
    }

    @Test
    void everyFamilyMemberIsRegisteredInTheCatalogThatRefinementHintsValidateAgainst() {
        // Membership in all() is load-bearing: RefinementHint validates `reason ∈ all()`, so a code
        // outside it can be reported with no remediation attached.
        assertThat(SearchDiagnosticCodes.QUERY_BOUND_CODES).hasSize(10); // 385's seven + 388's three rewrite-time codes
        assertThat(SearchDiagnosticCodes.all()).containsAll(SearchDiagnosticCodes.QUERY_BOUND_CODES);
        assertThat(SearchDiagnosticCodes.QUERY_BOUND_CODES)
                .as("every member is namespaced so an agent can route the family without a lookup")
                .allSatisfy(code -> assertThat(code).startsWith("query_bound."));
        assertThat(SearchDiagnosticCodes.QUERY_BOUND_CODES)
                .doesNotHaveDuplicates();
    }
}
