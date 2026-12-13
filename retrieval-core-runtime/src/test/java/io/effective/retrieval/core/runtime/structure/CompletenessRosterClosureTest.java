package io.effective.retrieval.core.runtime.structure;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import io.effective.retrieval.core.api.model.structure.CompletenessView;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 339 — closure of the bound roster against its own ordering table.
 *
 * <p>{@code CompletenessViewMapper} sorts by {@code BUCKETS.getOrDefault(name, 3)}. That default is a
 * silent one: a bound name nobody assigned a bucket still sorts — it just sorts last, deterministically,
 * and no existing cell would notice. These cells make the omission loud instead, because the multi-bound
 * order is asserted exactly (SC-008(e)) and an unrostered name would quietly land outside the order the
 * spec pins.
 */
class CompletenessRosterClosureTest {

    /** Every name any emit site can pass to {@code bound(...)}, from evidence.md §3. */
    private static final Set<String> ROSTER = Set.of(
            "maxResults", "maxPaths", "limit",
            "budget", "maxDepth", "traceNodeBudget",
            "maxResponseSize", "maxContextItems", "claimCap");

    @Test
    void everyRosterNameSortsIntoARealBucketRatherThanTheSilentDefault() {
        // A name with an explicit bucket always sorts before one that fell through to the default.
        CompletenessView.BoundRef sentinel = CompletenessViewMapper.bound("zzz.unrostered", null);
        for (String name : ROSTER) {
            if (name.equals("claimCap")) {
                continue; // asserted separately below — it is deliberately outside the ordering table
            }
            CompletenessView view = CompletenessViewMapper.toView(true,
                    List.of(sentinel, CompletenessViewMapper.bound(name, null)),
                    NegativeClaimPosture.OPEN);

            assertThat(view.bounds().get(0).name())
                    .as("'%s' must have an explicit bucket. If it fell through to the default it would "
                            + "tie with an unknown name and the exact multi-bound order SC-008(e) pins "
                            + "would depend on nothing more than alphabetical luck", name)
                    .isEqualTo(name);
        }
    }

    @Test
    void claimCapIsDeliberatelyOutsideTheOrderingTableAndIsMarkedUnrelaxable() {
        CompletenessView.BoundRef claimCap = CompletenessViewMapper.bound("claimCap", 50);

        assertThat(claimCap.relaxable())
                .as("the review lane's claim cap is a hardcoded 50 with no caller input; an agent told it "
                        + "is relaxable would look for an argument that does not exist")
                .isFalse();
        assertThat(claimCap.limit()).isEqualTo(50);
    }

    @Test
    void relaxabilityIsATotalFunctionOfTheNameNotOfTheCallSite() {
        for (String name : ROSTER) {
            boolean first = CompletenessViewMapper.bound(name, 1).relaxable();
            boolean second = CompletenessViewMapper.bound(name, 999).relaxable();
            assertThat(first)
                    .as("'%s': relaxability must not vary with the limit value, or two surfaces reporting "
                            + "the same bound could disagree about whether an agent can act on it", name)
                    .isEqualTo(second);
        }
    }

    @Test
    void theBoundsListIsDefensivelyCopiedSoACallerCannotMutateAServedBlock() {
        java.util.List<CompletenessView.BoundRef> mutable = new java.util.ArrayList<>();
        mutable.add(CompletenessViewMapper.bound("maxResults", 20));

        CompletenessView view = CompletenessViewMapper.toView(false, mutable, NegativeClaimPosture.OPEN);
        mutable.clear();

        assertThat(view.bounds())
                .as("the block is built once and serialized later; a live reference to the caller's list "
                        + "would let an unrelated edit change what the response says after the fact")
                .hasSize(1);
    }

    @Test
    void aNullBoundsCollectionIsTreatedAsNoneRatherThanThrowing() {
        CompletenessView view = CompletenessViewMapper.toView(true, null, NegativeClaimPosture.OPEN);

        assertThat(view.state().token())
                .as("an emit site with nothing to report passes null on some paths; that is a plain empty "
                        + "result, not a crash and not a budget-partial")
                .isEqualTo("empty");
        assertThat(view.bounds()).isEmpty();
    }

    /**
     * Feature 388: the whole {@code query_bound.*} family sorts into the search-extent bucket — before
     * the response-size controls and after the result-count ones.
     *
     * <p>Pinned over the FAMILY LIST, not over a hand-copied roster: 385 listed its seven names in the
     * ordering table, 388 added three codes and listed none, and nothing caught it until the final
     * review — the record plumbing is generic, the table is a list of names. A code appended to the
     * family without a bucket now fails here, by name.
     */
    @Test
    void everyQueryBoundCodeSortsWithTheSearchExtentControls() {
        for (String code : io.effective.retrieval.core.api.model.SearchDiagnosticCodes.QUERY_BOUND_CODES) {
            CompletenessView view = CompletenessViewMapper.toView(true,
                    List.of(CompletenessViewMapper.bound("maxResponseSize", null),
                            CompletenessViewMapper.bound(code, null),
                            CompletenessViewMapper.bound("maxResults", null)),
                    NegativeClaimPosture.OPEN);
            assertThat(view.bounds()).extracting(CompletenessView.BoundRef::name)
                    .as("'%s' must sit between the result-count and the response-size controls", code)
                    .containsExactly("maxResults", code, "maxResponseSize");
            // And no member of the family may claim a caller can relax it: no control raises a
            // clause ceiling. Pinned through the variable-name `bound(...)` path, which is the one a
            // future emit site would reach for.
            assertThat(CompletenessViewMapper.bound(code, null).relaxable())
                    .as("'%s' is not relaxable", code).isFalse();
        }
        assertThat(io.effective.retrieval.core.api.model.SearchDiagnosticCodes.QUERY_BOUND_CODES).hasSize(10);
    }
}
