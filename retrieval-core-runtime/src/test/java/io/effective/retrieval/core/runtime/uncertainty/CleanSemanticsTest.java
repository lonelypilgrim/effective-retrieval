package io.effective.retrieval.core.runtime.uncertainty;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 167 (T018, US1, O-1/I-2) — clean semantics. A subject with ONLY INFERRED-but-pinned links + no
 * HEURISTIC/unpinned + {@code interfaceDispatchCount==0} is {@code clean:true} (always present);
 * {@code inferredLinkCount>0} is context only. HEURISTIC OR unpinned OR interfaceDispatch>0 flips
 * {@code clean:false} (SC-002).
 */
class CleanSemanticsTest {

    private static final UncertaintyReadModel MODEL = new UncertaintyReadModel();
    private static final String S = "java.method:S";

    @Test
    void inferredButPinnedIsClean() {
        GraphSnapshot snapshot = UncertaintyFixtures.builder()
                .add(S, "java.method", "S")
                .add("java.method:A", "java.method", "A")
                .add("java.method:B", "java.method", "B")
                .calls(S, "java.method:A", Confidence.INFERRED)
                .calls("java.method:B", S, Confidence.INFERRED)
                .build();
        UncertaintyBlock block = MODEL.compose(snapshot, snapshot.artifact(S).orElseThrow());
        assertThat(block.clean()).isTrue();
        assertThat(block.inferredLinkCount()).isEqualTo(2);
        assertThat(block.heuristicLinkCount()).isZero();
        assertThat(block.note()).isNull();
    }

    @Test
    void heuristicLinkFlipsClean() {
        GraphSnapshot snapshot = UncertaintyFixtures.builder()
                .add(S, "java.method", "S")
                .add("java.method:A", "java.method", "A")
                .calls(S, "java.method:A", Confidence.HEURISTIC)
                .build();
        assertThat(MODEL.compose(snapshot, snapshot.artifact(S).orElseThrow()).clean()).isFalse();
    }

    @Test
    void unpinnedCallFlipsClean() {
        GraphSnapshot snapshot = UncertaintyFixtures.builder()
                .add(S, "java.method", "S")
                .add("java.class:Base", "java.class", "Base")
                .fallbackCall(S, "java.class:Base", Confidence.INFERRED, 2)
                .build();
        UncertaintyBlock block = MODEL.compose(snapshot, snapshot.artifact(S).orElseThrow());
        assertThat(block.heuristicLinkCount()).isZero();
        assertThat(block.unpinnedCalls()).hasSize(1);
        assertThat(block.clean()).isFalse();
    }

    @Test
    void interfaceDispatchFlipsClean() {
        GraphSnapshot snapshot = UncertaintyFixtures.builder()
                .add(S, "java.method", "S")
                .add("java.interface:Repo", "java.interface", "Repo")
                .add("java.method:m", "java.method", "m")
                .calls(S, "java.method:m", Confidence.EXACT)
                .declares("java.interface:Repo", "java.method:m")
                .build();
        UncertaintyBlock block = MODEL.compose(snapshot, snapshot.artifact(S).orElseThrow());
        assertThat(block.heuristicLinkCount()).isZero();
        assertThat(block.unpinnedCalls()).isEmpty();
        assertThat(block.interfaceDispatchCount()).isEqualTo(1);
        assertThat(block.clean()).isFalse();
    }

    @Test
    void noNeighborsIsClean() {
        GraphSnapshot snapshot = UncertaintyFixtures.builder().add(S, "java.method", "S").build();
        UncertaintyBlock block = MODEL.compose(snapshot, snapshot.artifact(S).orElseThrow());
        assertThat(block.clean()).isTrue();
        assertThat(block.inferredLinkCount()).isZero();
    }
}
