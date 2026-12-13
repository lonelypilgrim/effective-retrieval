package io.effective.retrieval.core.api.model;

import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 280: the additive {@code graphExpand} control (13th component) — default OFF, a 5th
 * back-compat (12-arg full) ctor, a {@code withGraphExpand} wither, threaded false through every
 * existing back-compat ctor and {@code defaults()}. Mirrors the Feature-133 {@code includeFuzzyMatches}
 * template (data-model §1).
 */
class RetrievalControlsGraphExpandTest {

    @Test
    void defaultsGraphExpandOff() {
        assertThat(RetrievalControls.defaults().graphExpand()).isFalse();
    }

    @Test
    void backCompatNineArgConstructorDefaultsGraphExpandFalse() {
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of());
        assertThat(controls.graphExpand()).isFalse();
    }

    @Test
    void backCompatTenArgConstructorDefaultsGraphExpandFalse() {
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of(), DetailLevel.FULL);
        assertThat(controls.graphExpand()).isFalse();
    }

    @Test
    void backCompatElevenArgConstructorDefaultsGraphExpandFalse() {
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of(), DetailLevel.FULL, QueryFilters.empty());
        assertThat(controls.graphExpand()).isFalse();
    }

    @Test
    void backCompatTwelveArgFullConstructorDefaultsGraphExpandFalse() {
        // The prior canonical 12-arg signature (with includeFuzzyMatches) is preserved as the 5th
        // back-compat ctor and defaults the new 13th field to false.
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of(), DetailLevel.FULL, QueryFilters.empty(), true);
        assertThat(controls.graphExpand()).isFalse();
        assertThat(controls.includeFuzzyMatches()).isTrue();
    }

    @Test
    void witherFlipsOnlyTheGraphExpandFlagAndPreservesEverythingElse() {
        RetrievalControls base = RetrievalControls.defaults()
                .withIncludeFuzzyMatches(true)
                .withQueryFilters(new QueryFilters(Set.of("java.method"), Set.of(), Set.of(), Set.of(),
                        TestScope.PROD, Set.of()))
                .withDetailLevel(DetailLevel.STANDARD);
        RetrievalControls expanded = base.withGraphExpand(true);

        assertThat(expanded.graphExpand()).isTrue();
        assertThat(base.graphExpand()).isFalse();
        // Every other field is preserved across the wither.
        assertThat(expanded.minScore()).isEqualTo(base.minScore());
        assertThat(expanded.maxResults()).isEqualTo(base.maxResults());
        assertThat(expanded.bm25MaxCandidates()).isEqualTo(base.bm25MaxCandidates());
        assertThat(expanded.includeFuzzyMatches()).isTrue();
        assertThat(expanded.detailLevel()).isEqualTo(DetailLevel.STANDARD);
        assertThat(expanded.queryFilters()).isEqualTo(base.queryFilters());
    }

    @Test
    void otherWithersThreadGraphExpandThrough() {
        RetrievalControls expanded = RetrievalControls.defaults().withGraphExpand(true);
        assertThat(expanded.withDetailLevel(DetailLevel.STANDARD).graphExpand()).isTrue();
        assertThat(expanded.withQueryFilters(QueryFilters.empty()).graphExpand()).isTrue();
        assertThat(expanded.withIncludeFuzzyMatches(true).graphExpand()).isTrue();
    }

    @Test
    void compactCtorValidationUnaffectedByGraphExpand() {
        // Adding the 13th component does not relax the existing limit/score validation.
        assertThatThrownBy(() -> new RetrievalControls(-0.1, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of(), DetailLevel.FULL, QueryFilters.empty(), false, false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetrievalControls(0.25, 0, 32768, 8, 8, 200,
                true, Set.of(), Set.of(), DetailLevel.FULL, QueryFilters.empty(), false, true))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
