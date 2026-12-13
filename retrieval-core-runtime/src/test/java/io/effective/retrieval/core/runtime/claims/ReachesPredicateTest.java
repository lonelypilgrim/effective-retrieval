package io.effective.retrieval.core.runtime.claims;

import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T019 / FR-008, FR-016): bounded reachability.
 *
 * <p>Two properties matter more than the happy path. A search that stops early is
 * {@code BUDGET_PARTIAL} — UNKNOWN, never a negative, which is the honesty hole that killed the
 * original "intersect some traverse paths" design. And an out-of-range hop bound is a MALFORMED
 * CLAIM rather than a silent clamp: a caller who asks for 50 hops and quietly receives 10 has been
 * answered a different question than the one they asked.
 */
class ReachesPredicateTest {

    private final ClaimEvaluator evaluator = new ClaimEvaluator();

    /** a -> b -> c, plus an isolated island. */
    private GraphSnapshot chain() {
        return graph(List.of(
                artifact("java.method:a", "java.method", "a", "app.A#a()"),
                artifact("java.method:b", "java.method", "b", "app.B#b()"),
                artifact("java.method:c", "java.method", "c", "app.C#c()"),
                artifact("java.method:island", "java.method", "island", "app.I#island()")),
                List.of(link("java.method:a", "java.method:b", "calls"),
                        link("java.method:b", "java.method:c", "calls")));
    }

    @Test
    void reachedWithinTheBoundIsConfirmedAndNamesTheDepth() {
        ClaimResult r = evaluator.evaluate(chain(), registry(), null, reaches("a", "c", null, null));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(r.reason()).contains("depth 2");
    }

    @Test
    void aClosedSearchThatFindsNothingIsNotInGraphWithAnOpenPosture() {
        // A path crosses many relations, so the weakest link governs: this predicate never claims a
        // closed world even when every hop type it followed happens to be CLOSED.
        ClaimResult r = evaluator.evaluate(chain(), registry(), null, reaches("a", "island", null, null));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.NOT_IN_GRAPH);
        assertThat(r.posture()).isEqualTo(NegativeClaimPosture.OPEN);
    }

    @Test
    void aTooShortBoundIsNotInGraphRatherThanAFalseNegativeAboutTheProgram() {
        ClaimResult r = evaluator.evaluate(chain(), registry(), null, reaches("a", "c", 1, null));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.NOT_IN_GRAPH);
        assertThat(r.reason()).contains("1");
    }

    @Test
    void selfReachIsConfirmedAtZeroHops() {
        ClaimResult r = evaluator.evaluate(chain(), registry(), null, reaches("a", "a", null, null));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(r.reason()).contains("0");
    }

    @Test
    void anEdgeTypeFilterRestrictsThePath() {
        ClaimResult viaCalls = evaluator.evaluate(chain(), registry(), null,
                reaches("a", "c", null, List.of("calls")));
        assertThat(viaCalls.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);

        ClaimResult viaWrites = evaluator.evaluate(chain(), registry(), null,
                reaches("a", "c", null, List.of("writes")));
        assertThat(viaWrites.verdict()).isEqualTo(ClaimVerdict.NOT_IN_GRAPH);
    }

    @Test
    void hopBoundsOutOfRangeAreMalformedClaimsAndAreNeverSilentlyClamped() {
        for (int bad : new int[]{0, -1, FactClaim.MAX_HOPS_CEILING + 1}) {
            ClaimResult r = evaluator.evaluate(chain(), registry(), null, reaches("a", "c", bad, null));
            assertThat(r.verdict())
                    .describedAs("maxHops=%d must be rejected, not clamped", bad)
                    .isEqualTo(ClaimVerdict.NOT_REPRESENTABLE);
            assertThat(r.reason()).contains("maxHops");
        }
    }

    @Test
    void anAbsentBoundAppliesTheDeclaredDefault() {
        assertThat(FactClaim.DEFAULT_MAX_HOPS).isEqualTo(5);
        ClaimResult r = evaluator.evaluate(chain(), registry(), null, reaches("a", "c", null, null));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
    }
}
