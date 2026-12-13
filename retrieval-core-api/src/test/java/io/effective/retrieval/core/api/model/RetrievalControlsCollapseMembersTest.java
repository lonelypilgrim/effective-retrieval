package io.effective.retrieval.core.api.model;

import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 297: {@link RetrievalControls#collapseMembers} defaults and wither. */
class RetrievalControlsCollapseMembersTest {

    @Test
    void defaultsCollapseMembersFalse() {
        assertThat(RetrievalControls.defaults().collapseMembers()).isFalse();
    }

    @Test
    void backCompatRoleDemoteCtorDefaultsCollapseMembersFalse() {
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200, true, Set.of(),
                Set.of(), DetailLevel.STANDARD, QueryFilters.empty(), false, false, false, null, Set.of(),
                false, false, true);
        assertThat(controls.collapseMembers()).isFalse();
    }

    @Test
    void withCollapseMembersTruePreservesOtherFields() {
        RetrievalControls base = RetrievalControls.defaults().withRecallFloor(true).withGraphExpand(true);
        RetrievalControls toggled = base.withCollapseMembers(true);

        assertThat(toggled.collapseMembers()).isTrue();
        assertThat(toggled.recallFloor()).isTrue();
        assertThat(toggled.graphExpand()).isTrue();
        assertThat(toggled.maxResults()).isEqualTo(base.maxResults());
    }
}
