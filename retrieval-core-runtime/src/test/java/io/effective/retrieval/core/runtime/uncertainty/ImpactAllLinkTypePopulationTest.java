package io.effective.retrieval.core.runtime.uncertainty;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ImpactHop;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 167 (T029, US2, I-1) — impact counts span ALL traversed link types (not just {@code calls}): a
 * HEURISTIC non-{@code calls} hop (e.g. {@code renders}) IS counted. Documents that impact's population
 * differs from the fix-context/describe {@code calls}-neighborhood (per-surface honest, NOT cross-comparable).
 */
class ImpactAllLinkTypePopulationTest {

    private static final UncertaintyReadModel MODEL = new UncertaintyReadModel();

    @Test
    void heuristicNonCallsHopIsCountedOnImpact() {
        List<ImpactHop> hops = List.of(
                UncertaintyFixtures.hop("java.template:V", 1, "renders", Confidence.HEURISTIC),
                UncertaintyFixtures.hop("java.method:C", 1, "calls", Confidence.HEURISTIC));
        UncertaintyBlock block = MODEL.composeImpactSubset(hops);
        // BOTH the renders hop AND the calls hop count — all-link-type reachability.
        assertThat(block.heuristicLinkCount()).isEqualTo(2);
        assertThat(block.reasonSummary()).containsExactly("calls", "renders");
    }

    @Test
    void inferredNonCallsHopIsCountedAsInferred() {
        List<ImpactHop> hops = List.of(
                UncertaintyFixtures.hop("java.template:V", 1, "renders", Confidence.INFERRED));
        UncertaintyBlock block = MODEL.composeImpactSubset(hops);
        assertThat(block.inferredLinkCount()).isEqualTo(1);
        assertThat(block.heuristicLinkCount()).isZero();
        assertThat(block.clean()).isTrue();
    }
}
