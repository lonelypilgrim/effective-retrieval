package io.effective.retrieval.core.runtime.structure;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import io.effective.retrieval.core.api.model.structure.CompletenessState;
import io.effective.retrieval.core.api.model.structure.CompletenessView;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 339 — the mapper is the SOLE owner of FR-005b's bound order and of the {@code relaxable} flag,
 * so that six emit sites pass detector state and never re-encode either. Six independent orderings would
 * drift and only the surface that happened to be tested would catch it.
 */
class CompletenessViewMapperTest {

    @Test
    void aNonEmptyUncutResultEmitsNoBlockAtAll() {
        assertThat(CompletenessViewMapper.toView(false, List.of(), NegativeClaimPosture.OPEN))
                .as("silence is the signal that the visible rows are the whole answer (FR-004); a block "
                        + "on every response would train an agent to ignore it")
                .isNull();
    }

    @Test
    void emptyWithNoBoundIsEmptyNotBudgetPartial() {
        CompletenessView view =
                CompletenessViewMapper.toView(true, List.of(), NegativeClaimPosture.OPEN);

        assertThat(view.state()).isEqualTo(CompletenessState.EMPTY);
        assertThat(view.bounds()).isEmpty();
        assertThat(view.posture()).isEqualTo("open");
    }

    @Test
    void nonEmptyWithABoundIsTruncated() {
        CompletenessView view = CompletenessViewMapper.toView(
                false, List.of(CompletenessViewMapper.bound("maxResults", 20)), NegativeClaimPosture.OPEN);

        assertThat(view.state()).isEqualTo(CompletenessState.TRUNCATED);
        assertThat(view.bounds()).hasSize(1);
    }

    @Test
    void emptyWithABoundIsBudgetPartialEvenUnderClosed() {
        CompletenessView view = CompletenessViewMapper.toView(
                true, List.of(CompletenessViewMapper.bound("maxPaths", 15)), NegativeClaimPosture.CLOSED);

        assertThat(view.state())
                .as("a bound that cut the search means the set was never enumerated, so even a relation "
                        + "declaring completeness proves nothing here — this must not degrade to EMPTY "
                        + "just because posture is CLOSED")
                .isEqualTo(CompletenessState.BUDGET_PARTIAL);
        assertThat(view.posture()).isEqualTo("closed");
    }

    @Test
    void boundsAreOrderedAcrossBucketsThenByNameWithin() {
        CompletenessView view = CompletenessViewMapper.toView(false, List.of(
                CompletenessViewMapper.bound("maxResponseSize", 65536),
                CompletenessViewMapper.bound("traceNodeBudget", 10000),
                CompletenessViewMapper.bound("maxResults", 20),
                CompletenessViewMapper.bound("budget", 1),
                CompletenessViewMapper.bound("maxDepth", 8),
                CompletenessViewMapper.bound("limit", 50)), NegativeClaimPosture.OPEN);

        assertThat(view.bounds().stream().map(CompletenessView.BoundRef::name))
                .as("FR-005b: result-count controls, then search-extent, then response-size; ascending "
                        + "by name within each. The whole point of a total order is that a two-bound "
                        + "assertion never rests on an unstated tie-break")
                .containsExactly("limit", "maxResults", "budget", "maxDepth", "traceNodeBudget",
                        "maxResponseSize");
    }

    @Test
    void relaxableIsDerivedFromTheRosterNotFromTheCaller() {
        assertThat(CompletenessViewMapper.bound("traceNodeBudget", 10000).relaxable())
                .as("the server-side node budget (RetrievalService.java:1389) is in no tool's input "
                        + "schema, so no argument can raise it; saying otherwise hands the agent a knob "
                        + "that does nothing")
                .isFalse();
        assertThat(CompletenessViewMapper.bound("claimCap", 50).relaxable()).isFalse();
        assertThat(CompletenessViewMapper.bound("budget", 1).relaxable())
                .as("query_graph is the one surface where a search-extent bound IS a caller input")
                .isTrue();
        assertThat(CompletenessViewMapper.bound("maxResults", 20).relaxable()).isTrue();
    }

    @Test
    void anEmptyScopePostureOmitsTheKeyWhileTheBlockStillSurvivesCompaction() {
        CompletenessView view = CompletenessViewMapper.toView(true, List.of(), null);

        assertThat(view.posture())
                .as("FR-015: a null posture means the key is omitted — not 'open', which would state "
                        + "something about a scope containing no types")
                .isNull();
        assertThat(view.state())
                .as("FR-008: the block must still carry a preserved scalar, or ResponseJson would strip "
                        + "the whole object as empty and the response would silently say nothing")
                .isNotNull();
    }

    @Test
    void stateTokensAreTheWireStringsNotEnumNames() {
        assertThat(CompletenessState.EMPTY.token()).isEqualTo("empty");
        assertThat(CompletenessState.TRUNCATED.token()).isEqualTo("truncated");
        assertThat(CompletenessState.BUDGET_PARTIAL.token())
                .as("shares the token of ClaimVerdict.BUDGET_PARTIAL deliberately — same meaning, "
                        + "different scope, distinct type")
                .isEqualTo("budget-partial");
    }
}
