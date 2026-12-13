package io.effective.retrieval.core.api.model;

import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 287 (FR-010): the additive {@code includeLexical} control (14th component) — default OFF, a
 * new back-compat (13-arg full) ctor, a {@code withIncludeLexical} wither, threaded false through every
 * existing back-compat ctor and {@code defaults()}. Mirrors the Feature-280 {@code graphExpand} template.
 */
class RetrievalControlsIncludeLexicalTest {

    @Test
    void defaultsIncludeLexicalOff() {
        assertThat(RetrievalControls.defaults().includeLexical()).isFalse();
    }

    @Test
    void backCompatNineArgConstructorDefaultsIncludeLexicalFalse() {
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of());
        assertThat(controls.includeLexical()).isFalse();
    }

    @Test
    void backCompatTwelveArgConstructorDefaultsIncludeLexicalFalse() {
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of(), DetailLevel.FULL, QueryFilters.empty(), true);
        assertThat(controls.includeLexical()).isFalse();
        assertThat(controls.includeFuzzyMatches()).isTrue();
    }

    @Test
    void backCompatThirteenArgFullConstructorDefaultsIncludeLexicalFalse() {
        // The prior canonical 13-arg signature (with graphExpand) is preserved as a back-compat ctor and
        // defaults the new 14th field to false.
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of(), DetailLevel.FULL, QueryFilters.empty(), true, true);
        assertThat(controls.includeLexical()).isFalse();
        assertThat(controls.includeFuzzyMatches()).isTrue();
        assertThat(controls.graphExpand()).isTrue();
    }

    @Test
    void witherFlipsOnlyTheIncludeLexicalFlagAndPreservesEverythingElse() {
        RetrievalControls base = RetrievalControls.defaults()
                .withIncludeFuzzyMatches(true)
                .withGraphExpand(true)
                .withQueryFilters(new QueryFilters(Set.of("java.method"), Set.of(), Set.of(), Set.of(),
                        TestScope.PROD, Set.of()))
                .withDetailLevel(DetailLevel.STANDARD);
        RetrievalControls expanded = base.withIncludeLexical(true);

        assertThat(expanded.includeLexical()).isTrue();
        assertThat(base.includeLexical()).isFalse();
        // Every other field is preserved across the wither.
        assertThat(expanded.minScore()).isEqualTo(base.minScore());
        assertThat(expanded.maxResults()).isEqualTo(base.maxResults());
        assertThat(expanded.bm25MaxCandidates()).isEqualTo(base.bm25MaxCandidates());
        assertThat(expanded.includeFuzzyMatches()).isTrue();
        assertThat(expanded.graphExpand()).isTrue();
        assertThat(expanded.detailLevel()).isEqualTo(DetailLevel.STANDARD);
        assertThat(expanded.queryFilters()).isEqualTo(base.queryFilters());
    }

    @Test
    void otherWithersThreadIncludeLexicalThrough() {
        RetrievalControls expanded = RetrievalControls.defaults().withIncludeLexical(true);
        assertThat(expanded.withDetailLevel(DetailLevel.STANDARD).includeLexical()).isTrue();
        assertThat(expanded.withQueryFilters(QueryFilters.empty()).includeLexical()).isTrue();
        assertThat(expanded.withIncludeFuzzyMatches(true).includeLexical()).isTrue();
        assertThat(expanded.withGraphExpand(true).includeLexical()).isTrue();
    }

    @Test
    void compactCtorValidationUnaffectedByIncludeLexical() {
        // Adding the 14th component does not relax the existing limit/score validation.
        assertThatThrownBy(() -> new RetrievalControls(-0.1, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of(), DetailLevel.FULL, QueryFilters.empty(), false, false, false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetrievalControls(0.25, 0, 32768, 8, 8, 200,
                true, Set.of(), Set.of(), DetailLevel.FULL, QueryFilters.empty(), false, true, true))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
