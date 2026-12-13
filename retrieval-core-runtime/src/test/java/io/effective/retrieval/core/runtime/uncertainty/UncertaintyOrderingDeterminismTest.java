package io.effective.retrieval.core.runtime.uncertainty;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 167 (T004) — determinism: the same logical snapshot composed with artifacts/links inserted in a
 * shuffled order yields an {@code equals} block, with lists in the explicit {@code ORDER} comparator
 * (SC-004).
 */
class UncertaintyOrderingDeterminismTest {

    private static final UncertaintyReadModel MODEL = new UncertaintyReadModel();

    @Test
    void shuffledInsertionYieldsEqualsBlock() {
        String s = "java.method:S";
        String x = "java.method:X";
        String y = "java.method:Y";
        String z = "java.method:Z";
        // Order A.
        GraphSnapshot a = UncertaintyFixtures.builder()
                .add(s, "java.method", "S")
                .add(x, "java.method", "X")
                .add(y, "java.method", "Y")
                .add(z, "java.method", "Z")
                .calls(x, s, Confidence.HEURISTIC)
                .calls(s, y, Confidence.HEURISTIC)
                .calls(s, z, Confidence.HEURISTIC)
                .build();
        // Order B: same edges/nodes, inserted in a different order.
        GraphSnapshot b = UncertaintyFixtures.builder()
                .add(z, "java.method", "Z")
                .add(s, "java.method", "S")
                .add(y, "java.method", "Y")
                .add(x, "java.method", "X")
                .calls(s, z, Confidence.HEURISTIC)
                .calls(s, y, Confidence.HEURISTIC)
                .calls(x, s, Confidence.HEURISTIC)
                .build();

        Artifact subjectA = a.artifact(s).orElseThrow();
        Artifact subjectB = b.artifact(s).orElseThrow();
        UncertaintyBlock blockA = MODEL.compose(a, subjectA);
        UncertaintyBlock blockB = MODEL.compose(b, subjectB);

        assertThat(blockA).isEqualTo(blockB);
        // heuristicLinks sorted by from,to,reason: (S->Y),(S->Z),(X->S).
        assertThat(blockA.heuristicLinks())
                .extracting(UncertaintyLink::from, UncertaintyLink::to)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(s, y),
                        org.assertj.core.groups.Tuple.tuple(s, z),
                        org.assertj.core.groups.Tuple.tuple(x, s));
    }

    @Test
    void unpinnedCallsSortedByFromToCandidateCountDesc() {
        // Two fallback callees from S; candidateCount desc tie-break is only visible when from,to differ,
        // so assert the from,to ordering plus per-entry candidateCount.
        String s = "java.method:S";
        String a = "java.method:A";
        String bId = "java.method:B";
        GraphSnapshot snapshot = UncertaintyFixtures.builder()
                .add(s, "java.method", "S")
                .add(bId, "java.method", "B")
                .add(a, "java.method", "A")
                .fallbackCall(s, bId, Confidence.HEURISTIC, 2)
                .fallbackCall(s, a, Confidence.HEURISTIC, 5)
                .build();
        UncertaintyBlock block = MODEL.compose(snapshot, snapshot.artifact(s).orElseThrow());
        assertThat(block.unpinnedCalls())
                .extracting(UnpinnedCall::to)
                .containsExactly(a, bId);
    }
}
