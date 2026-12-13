package io.effective.retrieval.core.runtime.uncertainty;

import io.effective.retrieval.core.api.model.structure.UncertaintyView;
import io.effective.retrieval.core.runtime.structure.UncertaintyViewMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 167 (T007, C-2) — {@link UncertaintyViewMapper}: every field of the source block equals the mapped
 * view (no dropped/mistranslated field), across a populated, a clean, and a truncated fixture (SC-011). A REAL
 * second drift surface.
 */
class UncertaintyViewMapperTest {

    @Test
    void nullBlockMapsToNullView() {
        assertThat(UncertaintyViewMapper.toView(null)).isNull();
    }

    @Test
    void populatedBlockProjectsEveryField() {
        UncertaintyLink link = new UncertaintyLink("a", "b", "calls/declaring-class-fallback");
        UnpinnedCall call = new UnpinnedCall("a", "c", "member unpinned among 4 declaring-class candidates", 4);
        UncertaintyBlock block = new UncertaintyBlock(false, 3, 7, List.of(link), List.of(call), 1,
                List.of(), false, 0, null, "heuristic links present — consider validate_refactoring", 1);

        UncertaintyView view = UncertaintyViewMapper.toView(block);
        assertEquivalent(block, view);
        assertThat(view.heuristicLinks()).containsExactly(new UncertaintyView.Link("a", "b",
                "calls/declaring-class-fallback"));
        assertThat(view.unpinnedCalls()).containsExactly(new UncertaintyView.UnpinnedCall("a", "c",
                "member unpinned among 4 declaring-class candidates", 4));
    }

    @Test
    void cleanBlockProjectsCleanView() {
        assertEquivalent(UncertaintyBlock.cleanBlock(), UncertaintyViewMapper.toView(UncertaintyBlock.cleanBlock()));
    }

    @Test
    void truncatedBlockProjectsEveryField() {
        UncertaintyLink link = new UncertaintyLink("a", "b", "calls/unknown");
        UncertaintyBlock block = new UncertaintyBlock(false, 1, 0, List.of(link), List.of(), 0, List.of(),
                true, 5, "uncertainty@after=a|b",
                "heuristic links present — consider validate_refactoring", 0);
        assertEquivalent(block, UncertaintyViewMapper.toView(block));
    }

    @Test
    void impactSubsetBlockProjectsReasonSummary() {
        UncertaintyBlock block = new UncertaintyBlock(false, 2, 5, List.of(), List.of(), 0,
                List.of("calls", "renders"), false, 0, null,
                "heuristic impacted hops present — blast radius partly inferred", 0);
        UncertaintyView view = UncertaintyViewMapper.toView(block);
        assertEquivalent(block, view);
        assertThat(view.reasonSummary()).containsExactly("calls", "renders");
    }

    private static void assertEquivalent(UncertaintyBlock block, UncertaintyView view) {
        assertThat(view.clean()).isEqualTo(block.clean());
        assertThat(view.heuristicLinkCount()).isEqualTo(block.heuristicLinkCount());
        assertThat(view.inferredLinkCount()).isEqualTo(block.inferredLinkCount());
        assertThat(view.heuristicLinks()).hasSameSizeAs(block.heuristicLinks());
        assertThat(view.unpinnedCalls()).hasSameSizeAs(block.unpinnedCalls());
        assertThat(view.interfaceDispatchCount()).isEqualTo(block.interfaceDispatchCount());
        assertThat(view.reasonSummary()).isEqualTo(block.reasonSummary());
        assertThat(view.truncated()).isEqualTo(block.truncated());
        assertThat(view.omittedCount()).isEqualTo(block.omittedCount());
        assertThat(view.followupHandle()).isEqualTo(block.followupHandle());
        assertThat(view.note()).isEqualTo(block.note());
    }
}
