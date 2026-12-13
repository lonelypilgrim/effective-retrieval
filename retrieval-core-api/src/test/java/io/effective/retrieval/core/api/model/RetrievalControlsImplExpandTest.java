package io.effective.retrieval.core.api.model;

import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 293: the additive {@code implExpand} control (17th component) — default OFF, back-compat ctor,
 * {@code withImplExpand}, threaded false through every existing back-compat ctor and {@code defaults()}.
 */
class RetrievalControlsImplExpandTest {

    @Test
    void defaultsImplExpandOff() {
        assertThat(RetrievalControls.defaults().implExpand()).isFalse();
    }

    @Test
    void backCompatNineArgConstructorDefaultsImplExpandFalse() {
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of());
        assertThat(controls.implExpand()).isFalse();
    }

    @Test
    void backCompatTwelveArgFullConstructorDefaultsImplExpandFalse() {
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of(), DetailLevel.FULL, QueryFilters.empty(), true);
        assertThat(controls.implExpand()).isFalse();
        assertThat(controls.graphExpand()).isFalse();
    }

    @Test
    void backCompatSixteenArgCanonicalConstructorDefaultsImplExpandFalse() {
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of(), DetailLevel.FULL, QueryFilters.empty(), false, false, false,
                null, Set.of());
        assertThat(controls.implExpand()).isFalse();
    }

    @Test
    void witherFlipsOnlyImplExpandAndPreservesEverythingElse() {
        RetrievalControls base = RetrievalControls.defaults()
                .withGraphExpand(true)
                .withIncludeFuzzyMatches(true);
        RetrievalControls expanded = base.withImplExpand(true);

        assertThat(expanded.implExpand()).isTrue();
        assertThat(base.implExpand()).isFalse();
        assertThat(expanded.graphExpand()).isTrue();
        assertThat(base.graphExpand()).isTrue();
    }

    @Test
    void implExpandIsOrthogonalToGraphExpand() {
        RetrievalControls base = RetrievalControls.defaults();
        assertThat(base.withGraphExpand(true).implExpand()).isFalse();
        assertThat(base.withImplExpand(true).graphExpand()).isFalse();
        assertThat(base.withGraphExpand(true).withImplExpand(true).graphExpand()).isTrue();
        assertThat(base.withGraphExpand(true).withImplExpand(true).implExpand()).isTrue();
    }

    @Test
    void otherWithersThreadImplExpandThrough() {
        RetrievalControls expanded = RetrievalControls.defaults().withImplExpand(true);
        assertThat(expanded.withDetailLevel(DetailLevel.STANDARD).implExpand()).isTrue();
        assertThat(expanded.withGraphExpand(true).implExpand()).isTrue();
    }

    @Test
    void compactCtorValidationUnaffectedByImplExpand() {
        assertThatThrownBy(() -> new RetrievalControls(-0.1, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of(), DetailLevel.FULL, QueryFilters.empty(), false, false, false,
                null, Set.of(), true))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
