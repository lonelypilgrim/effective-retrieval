package io.effective.retrieval.core.runtime.uncertainty;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ImpactHop;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 167 (T026, US2, C-2/SC-001) — the impact SUBSET: counts from the hops' confidence bands,
 * {@code reasonSummary} = sorted-distinct linkType names, and the full-surface lists empty/absent.
 */
class ImpactSubsetTest {

    private static final UncertaintyReadModel MODEL = new UncertaintyReadModel();

    @Test
    void twoHeuristicAndFiveCertainHopsYieldSubsetBlock() {
        List<ImpactHop> hops = List.of(
                UncertaintyFixtures.hop("java.method:H1", 1, "calls", Confidence.HEURISTIC),
                UncertaintyFixtures.hop("java.method:H2", 1, "renders", Confidence.HEURISTIC),
                UncertaintyFixtures.hop("java.method:E1", 1, "calls", Confidence.EXACT),
                UncertaintyFixtures.hop("java.method:E2", 2, "calls", Confidence.EXACT),
                UncertaintyFixtures.hop("java.method:M1", 2, "calls", Confidence.MANUAL),
                UncertaintyFixtures.hop("java.method:I1", 2, "renders", Confidence.INFERRED),
                UncertaintyFixtures.hop("java.method:I2", 3, "renders", Confidence.INFERRED));

        UncertaintyBlock block = MODEL.composeImpactSubset(hops);

        assertThat(block.heuristicLinkCount()).isEqualTo(2);
        assertThat(block.inferredLinkCount()).isEqualTo(2);
        // full-surface lists empty/absent on impact (C-2).
        assertThat(block.heuristicLinks()).isEmpty();
        assertThat(block.unpinnedCalls()).isEmpty();
        assertThat(block.interfaceDispatchCount()).isZero();
        // reasonSummary = sorted-distinct linkType names traversed.
        assertThat(block.reasonSummary()).containsExactly("calls", "renders");
        assertThat(block.clean()).isFalse();
        assertThat(block.note()).isEqualTo("heuristic impacted hops present — blast radius partly inferred");
    }

    @Test
    void allCertainHopsYieldCleanSubset() {
        List<ImpactHop> hops = List.of(
                UncertaintyFixtures.hop("java.method:E1", 1, "calls", Confidence.EXACT),
                UncertaintyFixtures.hop("java.method:I1", 2, "renders", Confidence.INFERRED));
        UncertaintyBlock block = MODEL.composeImpactSubset(hops);
        assertThat(block.clean()).isTrue();
        assertThat(block.heuristicLinkCount()).isZero();
        assertThat(block.inferredLinkCount()).isEqualTo(1);
        assertThat(block.reasonSummary()).containsExactly("calls", "renders");
        assertThat(block.note()).isNull();
    }
}
