package io.effective.retrieval.core.runtime.uncertainty;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 167 (T015, US1) — strict band counting over the {@code calls}-neighborhood. HEURISTIC callers fire
 * {@code heuristicLinkCount} + enumerated {@code heuristicLinks}; EXACT/MANUAL are NOT counted (FR-011);
 * INFERRED counts only in {@code inferredLinkCount} (SC-001).
 */
class FixContextUncertaintyBandsTest {

    private static final UncertaintyReadModel MODEL = new UncertaintyReadModel();
    private static final String S = "java.method:S";

    @Test
    void threeHeuristicCallersYieldCountAndOrderedRows() {
        GraphSnapshot snapshot = UncertaintyFixtures.builder()
                .add(S, "java.method", "S")
                .add("java.method:H1", "java.method", "H1")
                .add("java.method:H2", "java.method", "H2")
                .add("java.method:H3", "java.method", "H3")
                .add("java.method:E1", "java.method", "E1")
                .add("java.method:M1", "java.method", "M1")
                .add("java.method:I1", "java.method", "I1")
                .calls("java.method:H1", S, Confidence.HEURISTIC)
                .calls("java.method:H2", S, Confidence.HEURISTIC)
                .calls("java.method:H3", S, Confidence.HEURISTIC)
                .calls("java.method:E1", S, Confidence.EXACT)
                .calls("java.method:M1", S, Confidence.MANUAL)
                .calls("java.method:I1", S, Confidence.INFERRED)
                .build();

        UncertaintyBlock block = MODEL.compose(snapshot, snapshot.artifact(S).orElseThrow());

        assertThat(block.heuristicLinkCount()).isEqualTo(3);
        assertThat(block.heuristicLinks())
                .extracting(UncertaintyLink::from, UncertaintyLink::to, UncertaintyLink::reason)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("java.method:H1", S, "calls/unknown"),
                        org.assertj.core.groups.Tuple.tuple("java.method:H2", S, "calls/unknown"),
                        org.assertj.core.groups.Tuple.tuple("java.method:H3", S, "calls/unknown"));
        // EXACT + MANUAL NOT counted anywhere; INFERRED only in inferredLinkCount.
        assertThat(block.inferredLinkCount()).isEqualTo(1);
        assertThat(block.clean()).isFalse();
        assertThat(block.note()).isEqualTo("heuristic links present — consider validate_refactoring");
    }
}
