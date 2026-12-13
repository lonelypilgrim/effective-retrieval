package io.effective.retrieval.core.runtime.service.search;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 319 (ROADMAP #85) — the budget fill, stated as the invariants it must hold rather than as
 * a re-description of the loop.
 *
 * <p>The fill's BEHAVIOUR is exercised by {@link GraphExpansionRerankerTest} — the hub-fairness
 * case, the cap-contention case that proves the fill adds nothing when the quota already filled the
 * budget, and the enlarged feature-311 fixtures. What lives here is only the pair of constants that
 * correctness rests on, because a change to either would silently alter what "spare capacity" means
 * without failing anything else. The class name promises no more than that.
 */
class GraphExpansionBudgetFillTest {

    @Test
    void theQuotaIsStrictlySmallerThanTheGlobalCapOrTheFillCanNeverRun() {
        // If these two were equal the quota would never bind below the cap, the covers defect could
        // not have existed, and the fill would be dead code. The fill's whole premise is the gap.
        assertThat(GraphExpansionReranker.MAX_PER_SEED)
                .as("the per-seed quota must leave room for the fill to be meaningful")
                .isLessThan(GraphExpansionReranker.MAX_INJECTED);
    }

    @Test
    void theSeedWindowIsWideEnoughToProduceMoreThanOneSeedsWorthOfCandidates() {
        // The fill only matters when a single seed can out-supply its quota. MAX_SEEDS bounds how
        // many seeds compete for the same budget; pinning it here documents that the fairness rule
        // the fill preserves is a real constraint and not a formality.
        assertThat(GraphExpansionReranker.MAX_SEEDS)
                .as("more seeds than the cap can hold at quota ⇒ fairness genuinely binds sometimes")
                .isGreaterThan(GraphExpansionReranker.MAX_INJECTED / GraphExpansionReranker.MAX_PER_SEED);
    }
}
