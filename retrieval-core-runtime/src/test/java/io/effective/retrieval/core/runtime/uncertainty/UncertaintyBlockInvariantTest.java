package io.effective.retrieval.core.runtime.uncertainty;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 167 (T003) — the canonical SOLE-constructor invariants of {@link UncertaintyBlock}.
 */
class UncertaintyBlockInvariantTest {

    private static UncertaintyLink hl() {
        return new UncertaintyLink("a", "b", "calls/unknown");
    }

    private static UnpinnedCall uc() {
        return new UnpinnedCall("a", "c", "member unpinned among 3 declaring-class candidates", 3);
    }

    @Test
    void truncatedMustEqualOmittedPositive() {
        assertThatThrownBy(() -> new UncertaintyBlock(false, 0, 0, List.of(), List.of(), 0, List.of(),
                true, 0, "uncertainty@after=x", null, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("truncated must equal (omittedCount > 0)");
        assertThatThrownBy(() -> new UncertaintyBlock(false, 1, 0, List.of(hl()), List.of(), 0, List.of(),
                false, 2, null, "note", 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("truncated must equal (omittedCount > 0)");
    }

    @Test
    void cleanMustEqualNoDoubtAndNotTruncated() {
        // heuristicLinkCount>0 → not clean.
        assertThatThrownBy(() -> new UncertaintyBlock(true, 1, 0, List.of(hl()), List.of(), 0, List.of(),
                false, 0, null, null, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("clean must equal");
        // unpinnedCalls non-empty → not clean.
        assertThatThrownBy(() -> new UncertaintyBlock(true, 0, 0, List.of(), List.of(uc()), 0, List.of(),
                false, 0, null, null, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("clean must equal");
        // interfaceDispatchCount>0 → not clean.
        assertThatThrownBy(() -> new UncertaintyBlock(true, 0, 0, List.of(), List.of(), 1, List.of(),
                false, 0, null, null, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("clean must equal");
    }

    @Test
    void truncatedImpliesNotClean_I4() {
        // I-4: a truncated block can NEVER be clean even with zero doubt counts.
        assertThatThrownBy(() -> new UncertaintyBlock(true, 0, 0, List.of(), List.of(), 0, List.of(),
                true, 3, "uncertainty@after=x", null, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("clean must equal");
        // The legal truncated-but-not-clean form is accepted.
        UncertaintyBlock ok = new UncertaintyBlock(false, 0, 0, List.of(), List.of(), 0, List.of(),
                true, 3, "uncertainty@after=x", "heuristic links present — consider validate_refactoring", 0);
        assertThat(ok.clean()).isFalse();
        assertThat(ok.truncated()).isTrue();
    }

    @Test
    void truncatedRequiresFollowupAndUntruncatedForbidsIt() {
        assertThatThrownBy(() -> new UncertaintyBlock(false, 1, 0, List.of(hl()), List.of(), 0, List.of(),
                true, 1, "  ", "note", 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("non-blank followupHandle");
        assertThatThrownBy(() -> new UncertaintyBlock(false, 1, 0, List.of(hl()), List.of(), 0, List.of(),
                false, 0, "uncertainty@after=x", "note", 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("null followupHandle");
    }

    @Test
    void cleanBlockMustHaveNullNote() {
        assertThatThrownBy(() -> new UncertaintyBlock(true, 0, 0, List.of(), List.of(), 0, List.of(),
                false, 0, null, "some note", 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("clean block must have a null note");
    }

    @Test
    void unpinnedTotalMustNotBeBelowTheCappedListSize_I1() {
        // I-1 (167 remediation): the TRUE total can never be below the enumerated (capped) list size.
        assertThatThrownBy(() -> new UncertaintyBlock(false, 0, 0, List.of(), List.of(uc()), 0, List.of(),
                false, 0, null, "heuristic links present — consider validate_refactoring", 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unpinnedTotal");
        // A truncated block whose total exceeds the kept list size is legal.
        UncertaintyBlock ok = new UncertaintyBlock(false, 0, 0, List.of(), List.of(uc()), 0, List.of(),
                true, 5, "uncertainty@after=x", "heuristic links present — consider validate_refactoring", 6);
        assertThat(ok.unpinnedTotal()).isEqualTo(6);
        assertThat(ok.unpinnedCalls()).hasSize(1);
    }

    @Test
    void nullListsBecomeEmptyImmutable() {
        UncertaintyBlock block = new UncertaintyBlock(true, 0, 0, null, null, 0, null, false, 0, null, null, 0);
        assertThat(block.heuristicLinks()).isEmpty();
        assertThat(block.unpinnedCalls()).isEmpty();
        assertThat(block.reasonSummary()).isEmpty();
        assertThatThrownBy(() -> block.heuristicLinks().add(hl()))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void cleanFactoryProducesPresentCleanBlock() {
        UncertaintyBlock block = UncertaintyBlock.cleanBlock();
        assertThat(block.clean()).isTrue();
        assertThat(block.heuristicLinkCount()).isZero();
        assertThat(block.inferredLinkCount()).isZero();
        assertThat(block.interfaceDispatchCount()).isZero();
        assertThat(block.truncated()).isFalse();
        assertThat(block.omittedCount()).isZero();
        assertThat(block.followupHandle()).isNull();
        assertThat(block.note()).isNull();
        assertThat(block.unpinnedTotal()).isZero();
    }
}
