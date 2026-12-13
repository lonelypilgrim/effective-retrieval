package io.effective.retrieval.core.runtime.claims;

import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.claims.ClaimBatchResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T021 / FR-002, FR-003): the batch envelope — what turns a capability into a phase.
 */
class ClaimBatchTest {

    private final CheckFactsService service = new CheckFactsService();

    private GraphSnapshot g() {
        return graph(List.of(
                artifact("java.method:a", "java.method", "a", "app.A#a()"),
                artifact("db.table:t", "db.table", "t", "public.t")),
                List.of(link("java.method:a", "db.table:t", "writes")));
    }

    private ClaimBatchResult check(List<FactClaim> claims) {
        return service.check(g(), registry(), null, claims, "FRESH", "generation-test");
    }

    @Test
    void resultsFollowSubmittedOrderAndDuplicatesYieldTwoResults() {
        List<FactClaim> claims = List.of(
                hasKind("a", "java.method"), hasKind("t", "db.table"), hasKind("a", "java.method"));
        ClaimBatchResult r = check(claims);
        assertThat(r.results()).hasSize(3);
        assertThat(r.results().get(0).claim()).isEqualTo(claims.get(0));
        assertThat(r.results().get(1).claim()).isEqualTo(claims.get(1));
        assertThat(r.results().get(2).claim())
                .describedAs("a duplicate is answered twice, not silently deduplicated")
                .isEqualTo(claims.get(2));
    }

    @Test
    void theRollupCarriesAllSixKeysIncludingZeros() {
        ClaimBatchResult r = check(List.of(hasKind("a", "java.method")));
        assertThat(r.rollup()).hasSize(6).containsKeys(ClaimVerdict.values());
        assertThat(r.rollup().get(ClaimVerdict.CONFIRMED)).isEqualTo(1);
        assertThat(r.rollup().get(ClaimVerdict.REFUTED))
                .describedAs("a caller must never distinguish 'no refutations' from 'key missing'")
                .isEqualTo(0);
    }

    @Test
    void hasRefutationIsTheOneLineAnswerAVerifyPhaseReads() {
        assertThat(check(List.of(hasKind("a", "java.method"))).hasRefutation()).isFalse();
        assertThat(check(List.of(hasKind("a", "db.table"))).hasRefutation()).isTrue();
    }

    @Test
    void overTheCapEvaluatesFiftyAndReportsAnExactOmittedCount() {
        List<FactClaim> claims = new ArrayList<>();
        for (int i = 0; i < FactClaim.MAX_CLAIMS_EVALUATED + 1; i++) {
            claims.add(hasKind("a", "java.method"));
        }
        ClaimBatchResult r = check(claims);
        assertThat(r.results()).hasSize(FactClaim.MAX_CLAIMS_EVALUATED);
        assertThat(r.omittedCount())
                .describedAs("never a silent drop")
                .isEqualTo(1);
    }

    @Test
    void theInputBoundSitsWellAboveTheEvaluationCap() {
        // If these were equal, an over-cap batch would be rejected at validation and the omitted
        // path would be unreachable through that surface -- the defect feature 215 ships today.
        assertThat(FactClaim.MAX_CLAIMS_ACCEPTED).isGreaterThan(FactClaim.MAX_CLAIMS_EVALUATED);
    }

    @Test
    void aBatchAboveTheInputBoundIsRejectedRatherThanTruncated() {
        List<FactClaim> tooMany = new ArrayList<>();
        for (int i = 0; i < FactClaim.MAX_CLAIMS_ACCEPTED + 1; i++) {
            tooMany.add(hasKind("a", "java.method"));
        }
        assertThatThrownBy(() -> check(tooMany)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void everyBatchCarriesFreshnessGenerationAndTheMandatoryCaveat() {
        ClaimBatchResult r = check(List.of(hasKind("a", "java.method")));
        assertThat(r.freshness()).isEqualTo("FRESH");
        assertThat(r.generationId()).isEqualTo("generation-test");
        assertThat(r.caveat()).isEqualTo(ClaimBatchResult.MANDATORY_CAVEAT);
        assertThat(r.vocabularyVersion()).isEqualTo(2);
    }
}
