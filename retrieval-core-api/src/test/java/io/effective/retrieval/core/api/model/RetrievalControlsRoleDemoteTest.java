package io.effective.retrieval.core.api.model;

import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 296: {@link RetrievalControls#roleDemote} defaults and wither. */
class RetrievalControlsRoleDemoteTest {

    @Test
    void defaultsRoleDemoteTrue() {
        assertThat(RetrievalControls.defaults().roleDemote()).isTrue();
    }

    @Test
    void backCompatRecallFloorCtorDefaultsRoleDemoteTrue() {
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200, true, Set.of(),
                Set.of(), DetailLevel.STANDARD, QueryFilters.empty(), false, false, false, null, Set.of(),
                false, false);
        assertThat(controls.roleDemote()).isTrue();
    }

    @Test
    void withRoleDemoteFalsePreservesOtherFields() {
        RetrievalControls base = RetrievalControls.defaults().withRecallFloor(true).withGraphExpand(true);
        RetrievalControls toggled = base.withRoleDemote(false);

        assertThat(toggled.roleDemote()).isFalse();
        assertThat(toggled.recallFloor()).isTrue();
        assertThat(toggled.graphExpand()).isTrue();
        assertThat(toggled.maxResults()).isEqualTo(base.maxResults());
    }
}
