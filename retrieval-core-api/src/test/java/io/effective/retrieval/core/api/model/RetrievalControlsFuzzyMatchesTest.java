package io.effective.retrieval.core.api.model;

import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 133: the {@code includeFuzzyMatches} control (default false, wither, back-compat ctor). */
class RetrievalControlsFuzzyMatchesTest {

    @Test
    void defaultsSuppressionOn() {
        assertThat(RetrievalControls.defaults().includeFuzzyMatches()).isFalse();
    }

    @Test
    void backCompatElevenArgConstructorDefaultsToFalse() {
        // The prior canonical 11-arg signature still compiles and defaults the new field to false.
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of(), DetailLevel.FULL, QueryFilters.empty());
        assertThat(controls.includeFuzzyMatches()).isFalse();
    }

    @Test
    void witherFlipsOnlyTheFuzzyFlagAndPreservesEverythingElse() {
        RetrievalControls base = RetrievalControls.defaults()
                .withQueryFilters(new QueryFilters(Set.of("java.method"), Set.of(), Set.of(), Set.of(),
                        TestScope.PROD, Set.of()))
                .withDetailLevel(DetailLevel.STANDARD);
        RetrievalControls fuzzy = base.withIncludeFuzzyMatches(true);

        assertThat(fuzzy.includeFuzzyMatches()).isTrue();
        assertThat(base.includeFuzzyMatches()).isFalse();
        // Every other field is preserved across the wither.
        assertThat(fuzzy.minScore()).isEqualTo(base.minScore());
        assertThat(fuzzy.maxResults()).isEqualTo(base.maxResults());
        assertThat(fuzzy.bm25MaxCandidates()).isEqualTo(base.bm25MaxCandidates());
        assertThat(fuzzy.detailLevel()).isEqualTo(DetailLevel.STANDARD);
        assertThat(fuzzy.queryFilters()).isEqualTo(base.queryFilters());
    }

    @Test
    void projectionAndFilterWithersPreserveAnAlreadySetFuzzyFlag() {
        // Regression: withProjection/withQueryFilters must thread includeFuzzyMatches through (they
        // previously rebuilt via the 11-arg form which would have dropped it to false).
        RetrievalControls fuzzy = RetrievalControls.defaults().withIncludeFuzzyMatches(true);
        assertThat(fuzzy.withDetailLevel(DetailLevel.STANDARD).includeFuzzyMatches()).isTrue();
        assertThat(fuzzy.withQueryFilters(QueryFilters.empty()).includeFuzzyMatches()).isTrue();
    }
}
