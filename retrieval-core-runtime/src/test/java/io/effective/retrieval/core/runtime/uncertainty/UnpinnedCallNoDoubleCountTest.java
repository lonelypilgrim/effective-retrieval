package io.effective.retrieval.core.runtime.uncertainty;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 167 (T016, US1, C3/SC-008) — a {@code declaring-class-fallback} callee (HEURISTIC,
 * {@code candidateCount>1}) appears in {@code unpinnedCalls} exactly ONCE and is counted once in
 * {@code heuristicLinkCount}; there is NO second list for the same link (no double count).
 */
class UnpinnedCallNoDoubleCountTest {

    private static final UncertaintyReadModel MODEL = new UncertaintyReadModel();
    private static final String S = "java.method:S";
    private static final String C = "java.class:Base";

    @Test
    void fallbackCalleeAppearsOnceAndIsCountedOnce() {
        GraphSnapshot snapshot = UncertaintyFixtures.builder()
                .add(S, "java.method", "S")
                .add(C, "java.class", "Base")
                .fallbackCall(S, C, Confidence.HEURISTIC, 4)
                .build();

        UncertaintyBlock block = MODEL.compose(snapshot, snapshot.artifact(S).orElseThrow());

        assertThat(block.unpinnedCalls()).hasSize(1);
        assertThat(block.unpinnedCalls().get(0).from()).isEqualTo(S);
        assertThat(block.unpinnedCalls().get(0).to()).isEqualTo(C);
        assertThat(block.unpinnedCalls().get(0).candidateCount()).isEqualTo(4);
        assertThat(block.unpinnedCalls().get(0).reason())
                .isEqualTo("member unpinned among 4 declaring-class candidates");
        // counted ONCE in heuristicLinkCount (the link is HEURISTIC) — and the heuristicLink row also present.
        assertThat(block.heuristicLinkCount()).isEqualTo(1);
        assertThat(block.heuristicLinks())
                .extracting(UncertaintyLink::reason)
                .containsExactly("calls/declaring-class-fallback");
    }

    @Test
    void duplicateFallbackLinkMergedToOneEntry() {
        // Two evidence rows for the same (from,to) merge into a single Link → at-most-once entry (C3).
        GraphSnapshot snapshot = UncertaintyFixtures.builder()
                .add(S, "java.method", "S")
                .add(C, "java.class", "Base")
                .fallbackCall(S, C, Confidence.HEURISTIC, 4)
                .fallbackCall(S, C, Confidence.HEURISTIC, 4)
                .build();
        UncertaintyBlock block = MODEL.compose(snapshot, snapshot.artifact(S).orElseThrow());
        assertThat(block.unpinnedCalls()).hasSize(1);
    }
}
