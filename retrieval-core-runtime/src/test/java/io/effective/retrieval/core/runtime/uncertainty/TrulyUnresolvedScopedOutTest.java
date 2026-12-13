package io.effective.retrieval.core.runtime.uncertainty;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 167 (T037, FR-004a) — a truly-unresolved call ({@code candidateCount==0}, or a
 * declaring-class-fallback with {@code candidateCount<=1}) is NOT surfaced as an {@code unpinnedCalls} entry.
 * The block surfaces declaring-class-fallback ambiguity among {@code >1} candidates; it does NOT claim to
 * surface truly-unresolved symbols (a documented limitation — the dangling link is dropped upstream).
 */
class TrulyUnresolvedScopedOutTest {

    private static final UncertaintyReadModel MODEL = new UncertaintyReadModel();
    private static final String S = "java.method:S";
    private static final String C = "java.class:Base";

    @Test
    void fallbackWithSingleCandidateIsNotAnUnpinnedEntry() {
        // declaring-class-fallback but candidateCount == 1 → the member is pinned, not ambiguous.
        GraphSnapshot snapshot = UncertaintyFixtures.builder()
                .add(S, "java.method", "S")
                .add(C, "java.class", "Base")
                .fallbackCall(S, C, Confidence.HEURISTIC, 1)
                .build();
        UncertaintyBlock block = MODEL.compose(snapshot, snapshot.artifact(S).orElseThrow());
        assertThat(block.unpinnedCalls()).isEmpty();
    }

    @Test
    void fallbackWithZeroCandidatesIsNotAnUnpinnedEntry() {
        // candidateCount == 0 (truly unresolved) → NOT surfaced as unpinned (documented FR-004a limitation).
        GraphSnapshot snapshot = UncertaintyFixtures.builder()
                .add(S, "java.method", "S")
                .add(C, "java.class", "Base")
                .fallbackCall(S, C, Confidence.HEURISTIC, 0)
                .build();
        UncertaintyBlock block = MODEL.compose(snapshot, snapshot.artifact(S).orElseThrow());
        assertThat(block.unpinnedCalls()).isEmpty();
        // the HEURISTIC band STILL counts as a heuristic link (the doubt is surfaced as a band, not unpinned).
        assertThat(block.heuristicLinkCount()).isEqualTo(1);
    }

    @Test
    void missingCandidateCountFieldIsNotAnUnpinnedEntry() {
        // declaring-class-fallback with NO candidateCount field at all → not surfaced as unpinned.
        GraphSnapshot snapshot = UncertaintyFixtures.builder()
                .add(S, "java.method", "S")
                .add(C, "java.class", "Base")
                .calls(S, C, Confidence.HEURISTIC,
                        UncertaintyFixtures.fields("resolutionStrategy", "declaring-class-fallback"))
                .build();
        UncertaintyBlock block = MODEL.compose(snapshot, snapshot.artifact(S).orElseThrow());
        assertThat(block.unpinnedCalls()).isEmpty();
    }
}
