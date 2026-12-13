package io.effective.retrieval.core.runtime.uncertainty;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 167 (T005) — per-list caps + the byte budget drop lowest-priority entries by {@code ORDER}, set the
 * exact {@code omittedCount}/{@code truncated}, and emit a non-blank {@code followupHandle} with the
 * {@code uncertainty@after=} prefix. The block+ENVELOPE co-residency (O-1) is verified on the served path in
 * {@code UncertaintyServedGoldenTest} (cross-module), not in isolation here.
 */
class UncertaintyCapsAndBudgetTest {

    private static final UncertaintyReadModel MODEL = new UncertaintyReadModel();

    @Test
    void perListCapDropsLowestPriorityAndMarksTruncation() {
        String s = "java.method:S";
        UncertaintyFixtures.Builder builder = UncertaintyFixtures.builder()
                .add(s, "java.method", "S");
        int total = UncertaintyBlock.MAX_HEURISTIC_LINKS + 7;
        for (int i = 0; i < total; i++) {
            // zero-padded callee ids so the ORDER (from,to,reason) is a stable lexical order.
            String callee = String.format("java.method:C%04d", i);
            builder.add(callee, "java.method", callee);
            builder.calls(s, callee, Confidence.HEURISTIC);
        }
        GraphSnapshot snapshot = builder.build();
        UncertaintyBlock block = MODEL.compose(snapshot, snapshot.artifact(s).orElseThrow());

        assertThat(block.heuristicLinkCount()).isEqualTo(total);
        assertThat(block.heuristicLinks()).hasSize(UncertaintyBlock.MAX_HEURISTIC_LINKS);
        assertThat(block.omittedCount()).isEqualTo(7);
        assertThat(block.truncated()).isTrue();
        assertThat(block.clean()).isFalse();
        assertThat(block.followupHandle()).startsWith(UncertaintyBlock.FOLLOWUP_PREFIX);
        // Lowest-priority (lexically-last callee) dropped: the kept last is C0049, not C0056.
        assertThat(block.heuristicLinks().get(UncertaintyBlock.MAX_HEURISTIC_LINKS - 1).to())
                .isEqualTo(String.format("java.method:C%04d", UncertaintyBlock.MAX_HEURISTIC_LINKS - 1));
    }

    @Test
    void byteBudgetTrimsTrailingEntriesUntilFit() {
        // Build many fallback callees (each long-reason entry) so the byte budget bites before the 50-cap could.
        String s = "java.method:S";
        UncertaintyFixtures.Builder builder = UncertaintyFixtures.builder()
                .add(s, "java.method", "S");
        int total = UncertaintyBlock.MAX_UNPINNED_CALLS;
        String longSuffix = "x".repeat(2000);
        for (int i = 0; i < total; i++) {
            String callee = String.format("java.method:Callee-%s-%04d", longSuffix, i);
            builder.add(callee, "java.method", callee);
            // INFERRED band so each fallback populates ONLY unpinnedCalls (not also a heuristicLink) —
            // isolating the byte-budget trim to one list.
            builder.fallbackCall(s, callee, Confidence.INFERRED, 3);
        }
        GraphSnapshot snapshot = builder.build();
        UncertaintyBlock block = MODEL.compose(snapshot, snapshot.artifact(s).orElseThrow());

        // The byte budget trimmed below the 50-cap; only unpinnedCalls are populated.
        assertThat(block.heuristicLinks()).isEmpty();
        assertThat(block.unpinnedCalls().size()).isLessThan(total);
        assertThat(block.truncated()).isTrue();
        assertThat(block.omittedCount()).isEqualTo(total - block.unpinnedCalls().size());
        assertThat(block.followupHandle()).startsWith(UncertaintyBlock.FOLLOWUP_PREFIX);
        // Within the budget after trimming.
        assertThat(serialize(block)).isLessThanOrEqualTo(UncertaintyBlock.BLOCK_BYTE_BUDGET);
    }

    @Test
    void callerSuppliedHeadroomTrimsTheBlockFurtherWhileTrueTotalsSurvive_I3() {
        // I-3 (167 remediation): the surface passes a tighter headroom than BLOCK_BYTE_BUDGET → the block trims
        // to min(BLOCK_BYTE_BUDGET, headroom). The true unpinnedTotal is preserved across the tighter trim.
        String s = "java.method:S";
        UncertaintyFixtures.Builder builder = UncertaintyFixtures.builder().add(s, "java.method", "S");
        int total = UncertaintyBlock.MAX_UNPINNED_CALLS;
        String longSuffix = "y".repeat(400);
        for (int i = 0; i < total; i++) {
            String callee = String.format("java.method:Callee-%s-%04d", longSuffix, i);
            builder.add(callee, "java.method", callee);
            builder.fallbackCall(s, callee, Confidence.INFERRED, 3);
        }
        GraphSnapshot snapshot = builder.build();
        var subject = snapshot.artifact(s).orElseThrow();

        UncertaintyBlock generous = MODEL.compose(snapshot, subject, UncertaintyBlock.BLOCK_BYTE_BUDGET);
        UncertaintyBlock tight = MODEL.compose(snapshot, subject, 4096);

        // the tighter headroom keeps strictly fewer entries and fits under the supplied budget.
        assertThat(tight.unpinnedCalls().size()).isLessThan(generous.unpinnedCalls().size());
        assertThat(serialize(tight)).isLessThanOrEqualTo(4096);
        // the true total survives both budgets (never under-reports despite the heavier trim).
        assertThat(tight.unpinnedTotal()).isEqualTo(total);
        assertThat(generous.unpinnedTotal()).isEqualTo(total);
        // a non-positive headroom clamps to a tiny budget → counts-only (everything omitted) but still honest.
        UncertaintyBlock zero = MODEL.compose(snapshot, subject, 0);
        assertThat(zero.unpinnedTotal()).isEqualTo(total);
        assertThat(zero.truncated()).isTrue();
    }

    private static int serialize(UncertaintyBlock block) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsBytes(block).length;
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new AssertionError(ex);
        }
    }
}
