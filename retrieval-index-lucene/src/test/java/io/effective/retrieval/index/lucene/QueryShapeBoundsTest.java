package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import java.util.ArrayList;
import java.util.List;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import java.util.function.IntPredicate;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.TermQuery;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 385 (T008/T009): the bound rules, and the engine boundary they are derived from.
 *
 * <p>The boundary is asserted against the engine itself rather than restated as a number. A cap
 * written from a remembered "1024" is off by one if the engine accepts 1,024 and refuses the
 * 1,025th — which is what it does, and which is what {@link #theEngineAcceptsTheCeilingAndRefusesOneMore()}
 * pins so the arithmetic below cannot drift away from it.
 */
class QueryShapeBoundsTest {

    @AfterEach
    void restoreBounds() {
        QueryShapeBounds.enableAllForTest();
    }

    @Test
    void theEngineAcceptsTheCeilingAndRefusesOneMore() {
        int ceiling = IndexSearcher.getMaxClauseCount();
        assertThat(build(ceiling)).as("a builder must accept exactly the ceiling").isTrue();
        assertThat(build(ceiling + 1)).as("and must refuse one more").isFalse();
    }

    @Test
    void theIssuedTokenBudgetIsTheCeilingDividedByTheThreeFieldFanOut() {
        // The site fans each issued token across three weighted fields, so the budget is a third of
        // the ceiling: 341 tokens produce 1,023 clauses; 342 produce 1,026 and throw.
        int budget = QueryShapeBounds.maxIssuedTokens();
        assertThat(budget * QueryShapeBounds.CLAUSES_PER_ISSUED_TOKEN)
                .isLessThanOrEqualTo(IndexSearcher.getMaxClauseCount());
        assertThat((budget + 1) * QueryShapeBounds.CLAUSES_PER_ISSUED_TOKEN)
                .isGreaterThan(IndexSearcher.getMaxClauseCount());
        assertThat(build(budget * QueryShapeBounds.CLAUSES_PER_ISSUED_TOKEN)).isTrue();
        assertThat(build((budget + 1) * QueryShapeBounds.CLAUSES_PER_ISSUED_TOKEN)).isFalse();
    }

    @Test
    void remainingBudgetIsPerBuilderAndNeverNegative() {
        int ceiling = QueryShapeBounds.clauseCeiling();
        assertThat(QueryShapeBounds.remainingClauseBudget(0)).isEqualTo(ceiling);
        assertThat(QueryShapeBounds.remainingClauseBudget(4)).isEqualTo(ceiling - 4);
        assertThat(QueryShapeBounds.remainingClauseBudget(ceiling)).isZero();
        assertThat(QueryShapeBounds.remainingClauseBudget(ceiling + 500)).isZero();
    }

    @Test
    void cappingRetainsThePrefixInTheOrderItWasGivenAndNeverReorders() {
        List<String> units = List.of("a", "b", "c", "d", "e");
        assertThat(QueryShapeBounds.capped(units, 3)).containsExactly("a", "b", "c");
        assertThat(QueryShapeBounds.capped(units, 1)).containsExactly("a");
        assertThat(QueryShapeBounds.capped(units, 0)).isEmpty();
    }

    @Test
    void cappingReturnsTheSameInstanceWhenNothingIsDropped() {
        // Identity, not equality. A call site uses this to tell "not bounded" from "bounded to
        // exactly its own size", which is what stops it constructing a QueryBound with dropped == 0.
        List<String> units = List.of("a", "b", "c");
        assertThat(QueryShapeBounds.capped(units, 3)).isSameAs(units);
        assertThat(QueryShapeBounds.capped(units, 99)).isSameAs(units);
        assertThat(QueryShapeBounds.capped(units, 2)).isNotSameAs(units);
    }

    @Test
    void aNegativeBudgetIsRejectedRatherThanSilentlyTreatedAsZero() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> QueryShapeBounds.capped(List.of("a"), -1));
    }

    @Test
    void theSabotageSeamReportsWhetherItTookEffectAndFailsClosedOnAnUnknownBound() {
        // The seam's return value is the whole point: four sabotages on the previous feature failed
        // to apply and each one read as a passing test. A mistyped reason must report false.
        assertThat(QueryShapeBounds.disableForTest("query_bound.no_such_bound")).isFalse();
        assertThat(QueryShapeBounds.isEnabled(SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED))
                .as("a failed sabotage must leave every bound active, not disable one by accident")
                .isTrue();

        assertThat(QueryShapeBounds.disableForTest(
                SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED)).isTrue();
        assertThat(QueryShapeBounds.isEnabled(
                SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED)).isFalse();
        assertThat(QueryShapeBounds.isEnabled(
                SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED))
                .as("disabling one bound must not disable its siblings")
                .isTrue();

        QueryShapeBounds.enableAllForTest();
        assertThat(QueryShapeBounds.isEnabled(
                SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED)).isTrue();
    }

    /** @return whether a builder accepts {@code n} clauses. */
    private static boolean build(int n) {
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        try {
            for (int i = 0; i < n; i++) {
                builder.add(new TermQuery(new Term("f", "t" + i)), BooleanClause.Occur.SHOULD);
            }
            new ArrayList<>(builder.build().clauses());
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    // ---------------------------------------------------------------- Feature 388: largestAccepted

    /** A monotone oracle: every k up to {@code limit} is accepted, everything above is refused. */
    private static IntPredicate acceptingUpTo(int limit, List<Integer> probes) {
        return k -> {
            probes.add(k);
            return k <= limit;
        };
    }

    @Test
    void aDeficitOfOneCostsExactlyOneProbe() {
        // The measured shape at the default ceiling: 385's cap leaves 1,023 clauses, two filters make
        // 1,025, and one fewer token fits. The first probe must be the answer.
        List<Integer> probes = new ArrayList<>();
        assertThat(QueryShapeBounds.largestAccepted(341, acceptingUpTo(340, probes))).isEqualTo(340);
        assertThat(probes).containsExactly(340);
    }

    @Test
    void theSearchStepsDownExponentiallyThenBisects() {
        // Deficit 7 of 1,020: probes 1019, 1018, 1016, 1012 (accepted), then bisect 1014, 1013.
        List<Integer> probes = new ArrayList<>();
        assertThat(QueryShapeBounds.largestAccepted(1_020, acceptingUpTo(1_013, probes))).isEqualTo(1_013);
        assertThat(probes).containsExactly(1_019, 1_018, 1_016, 1_012, 1_014, 1_013);
    }

    @Test
    void aLargeDeficitIsLogarithmicNotLinear() {
        List<Integer> probes = new ArrayList<>();
        assertThat(QueryShapeBounds.largestAccepted(1_020, acceptingUpTo(700, probes))).isEqualTo(700);
        assertThat(probes.size()).isLessThanOrEqualTo(2 * 9 + 1);
        assertThat(probes).allSatisfy(k -> assertThat(k).isBetween(1, 1_019));
    }

    @Test
    void nothingAcceptedYieldsZeroWithoutProbingZero() {
        // k = 0 is never asked: an empty prefix is not a query, it is a skipped tier (FR-012).
        List<Integer> probes = new ArrayList<>();
        assertThat(QueryShapeBounds.largestAccepted(8, acceptingUpTo(0, probes))).isZero();
        assertThat(probes).doesNotContain(0).isNotEmpty();
        assertThat(QueryShapeBounds.largestAccepted(1, acceptingUpTo(0, probes))).isZero();
    }

    @Test
    void everyAnswerIsAcceptedAndOneMoreIsNot() {
        // The contract over a sweep: the result is the boundary of the monotone oracle, never one
        // below it (a lost token) and never one above it (a refusal the caller would then hit).
        for (int refused = 2; refused <= 64; refused++) {
            for (int limit = 0; limit < refused; limit++) {
                List<Integer> probes = new ArrayList<>();
                int answer = QueryShapeBounds.largestAccepted(refused, acceptingUpTo(limit, probes));
                assertThat(answer).as("refused=%d limit=%d", refused, limit).isEqualTo(limit);
                int upper = refused - 1;
                assertThat(probes).as("probes stay inside (0, refused)").allSatisfy(
                        k -> assertThat(k).isBetween(1, upper));
            }
        }
    }
}
