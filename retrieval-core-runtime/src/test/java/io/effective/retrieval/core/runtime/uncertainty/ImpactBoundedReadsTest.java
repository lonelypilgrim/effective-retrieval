package io.effective.retrieval.core.runtime.uncertainty;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ImpactHop;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 167 (T027, US2, SC-010) — the impact subset is computed from the {@code ImpactResult} hops the
 * traversal already holds, with NO additional snapshot reads. The guarantee is STRUCTURAL: the only
 * impact-subset composer ({@code composeImpactSubset}) takes a {@code List<ImpactHop>} and NO
 * {@code GraphSnapshot}, so it physically cannot perform a per-hop {@code linksFrom}/{@code linksTo}/
 * {@code artifact} read.
 */
class ImpactBoundedReadsTest {

    @Test
    void composeImpactSubsetTakesNoGraphSnapshotParameter() {
        Method composer = Arrays.stream(UncertaintyReadModel.class.getMethods())
                .filter(m -> m.getName().equals("composeImpactSubset"))
                .findFirst()
                .orElseThrow();
        // exactly one parameter, the hop list — NO GraphSnapshot (so no read path exists).
        assertThat(composer.getParameterCount()).isEqualTo(1);
        assertThat(composer.getParameterTypes()[0]).isEqualTo(List.class);
        assertThat(Arrays.stream(composer.getParameterTypes()))
                .noneMatch(t -> t.getSimpleName().equals("GraphSnapshot"));
    }

    @Test
    void composesPurelyFromTheGivenHops() {
        List<ImpactHop> hops = List.of(
                UncertaintyFixtures.hop("java.method:H1", 1, "calls", Confidence.HEURISTIC),
                UncertaintyFixtures.hop("java.method:E1", 1, "calls", Confidence.EXACT));
        UncertaintyBlock block = new UncertaintyReadModel().composeImpactSubset(hops);
        assertThat(block.heuristicLinkCount()).isEqualTo(1);
    }
}
