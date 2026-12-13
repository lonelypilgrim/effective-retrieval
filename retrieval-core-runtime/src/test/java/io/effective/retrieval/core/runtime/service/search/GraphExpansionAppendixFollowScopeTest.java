package io.effective.retrieval.core.runtime.service.search;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.schema.RankingScopeBaseline;
import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 526 (FR-003): the appendix's effective scope with plugin-declared follows, asserted name for name over
 * {@code graphExpand} × {@code semanticGroupExpand} × {@code implExpand} × declared set. The declared set joins the
 * frozen scope whenever {@code graphExpand} is on, independent of {@code semanticGroupExpand}, and never otherwise.
 */
class GraphExpansionAppendixFollowScopeTest {

    private static final String DECLARED = "acme.route.handled_by";
    private static final Set<String> FOLLOWS = Set.of(DECLARED);
    /** A tier scope that already holds the declared type (it is CROSS_STACK in the real registry). */
    private static final Set<String> TIER_WITH = Set.of(DECLARED, "acme.tier.only");
    /** A tier scope that does not. */
    private static final Set<String> TIER_WITHOUT = Set.of("acme.tier.only");

    private static RetrievalControls controls(boolean graph, boolean semantic, boolean impl) {
        return RetrievalControls.defaults().withGraphExpand(graph).withSemanticGroupExpand(semantic)
                .withImplExpand(impl);
    }

    @SafeVarargs
    private static Set<String> union(Set<String>... parts) {
        Set<String> all = new LinkedHashSet<>();
        for (Set<String> part : parts) {
            all.addAll(part);
        }
        return all;
    }

    private static final Set<String> FROZEN = RankingScopeBaseline.frozen().appendixScope();
    private static final Set<String> IMPL = GraphExpansionReranker.IMPL_SCOPED_LINK_TYPES;

    @Test
    void graphExpandOnAddsTheDeclaredSetWithoutTheTierControl() {
        assertThat(GraphExpansionReranker.effectiveScope(controls(true, false, false), FOLLOWS))
                .containsExactlyInAnyOrderElementsOf(union(FROZEN, FOLLOWS));
        assertThat(GraphExpansionReranker.effectiveScope(controls(true, false, false), FOLLOWS, TIER_WITHOUT))
                .containsExactlyInAnyOrderElementsOf(union(FROZEN, FOLLOWS));
    }

    @Test
    void anEmptyDeclaredSetIsTheFrozenScope() {
        assertThat(GraphExpansionReranker.effectiveScope(controls(true, false, false), Set.of()))
                .containsExactlyInAnyOrderElementsOf(FROZEN);
    }

    @Test
    void theTierControlUnionsBothAndAnOverlapCountsOnce() {
        assertThat(GraphExpansionReranker.effectiveScope(controls(true, true, false), FOLLOWS, TIER_WITHOUT))
                .containsExactlyInAnyOrderElementsOf(union(FROZEN, FOLLOWS, TIER_WITHOUT));
        assertThat(GraphExpansionReranker.effectiveScope(controls(true, true, false), FOLLOWS, TIER_WITH))
                .containsExactlyInAnyOrderElementsOf(union(FROZEN, TIER_WITH));
        assertThat(GraphExpansionReranker.effectiveScope(controls(true, true, false), Set.of(), TIER_WITHOUT))
                .containsExactlyInAnyOrderElementsOf(union(FROZEN, TIER_WITHOUT));
    }

    @Test
    void graphExpandOffIgnoresTheDeclaredSetWhateverTheOtherControls() {
        assertThat(GraphExpansionReranker.effectiveScope(controls(false, false, false), FOLLOWS, TIER_WITH)).isEmpty();
        assertThat(GraphExpansionReranker.effectiveScope(controls(false, true, false), FOLLOWS, TIER_WITH)).isEmpty();
        assertThat(GraphExpansionReranker.effectiveScope(controls(false, false, true), FOLLOWS, TIER_WITH))
                .containsExactlyInAnyOrderElementsOf(IMPL);
        assertThat(GraphExpansionReranker.effectiveScope(controls(false, true, true), FOLLOWS, TIER_WITH))
                .containsExactlyInAnyOrderElementsOf(IMPL);
    }

    @Test
    void inheritanceJoinsTheDeclaredSetWhenBothAreOn() {
        assertThat(GraphExpansionReranker.effectiveScope(controls(true, false, true), FOLLOWS, TIER_WITHOUT))
                .containsExactlyInAnyOrderElementsOf(union(FROZEN, FOLLOWS, IMPL));
        assertThat(GraphExpansionReranker.effectiveScope(controls(true, true, true), FOLLOWS, TIER_WITHOUT))
                .containsExactlyInAnyOrderElementsOf(union(FROZEN, FOLLOWS, TIER_WITHOUT, IMPL));
    }
}
