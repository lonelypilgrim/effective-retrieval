package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.lucene.search.IndexSearcher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * Feature 385 (FR-005): the token budget tracks the engine's configured ceiling rather than a
 * remembered 341.
 *
 * <p><b>{@code @Isolated}, and that is load-bearing.</b> {@code IndexSearcher.setMaxClauseCount} is
 * JVM-global, this suite runs test classes concurrently inside one JVM (see the root POM's
 * {@code junit.jupiter.execution.parallel.mode.classes.default}), and three sibling tests pin the
 * exact numbers 1,020 / 1,024 / 341 that this mutation moves. Left in a shared class, this test
 * would fail its neighbours at random — the same hazard that made the sabotage seam thread-confined,
 * and the reason it lives alone here rather than beside the other bound rules.
 */
@Isolated
class ClauseCeilingIsReadNotHardCodedTest {

    @Test
    void theBudgetTracksANonDefaultCeilingRatherThanAHardCodedNumber() {
        int original = IndexSearcher.getMaxClauseCount();
        try {
            IndexSearcher.setMaxClauseCount(300);
            assertThat(QueryShapeBounds.clauseCeiling()).isEqualTo(300);
            assertThat(QueryShapeBounds.maxIssuedTokens())
                    .as("a literal 341 passes every other test in this feature and is wrong here")
                    .isEqualTo(100);

            IndexSearcher.setMaxClauseCount(2048);
            assertThat(QueryShapeBounds.maxIssuedTokens()).isEqualTo(682);
        } finally {
            IndexSearcher.setMaxClauseCount(original);
        }
        assertThat(QueryShapeBounds.clauseCeiling())
                .as("the ceiling must be restored for every later test in this JVM")
                .isEqualTo(original);
    }
}
