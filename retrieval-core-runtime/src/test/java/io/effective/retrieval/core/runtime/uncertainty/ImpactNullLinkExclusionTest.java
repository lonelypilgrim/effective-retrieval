package io.effective.retrieval.core.runtime.uncertainty;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ImpactHop;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 167 (T028, US2, I-2/SC-012) — a hop whose discovery link is null defaults structurally to HEURISTIC
 * with {@code linkType="unknown"} ({@code GraphTraversalService.confidence(null)}/{@code linkType(null)}). That
 * is a lookup MISS, NOT doubt: it is EXCLUDED from {@code heuristicLinkCount} and does NOT flip {@code clean}.
 * A REAL HEURISTIC hop (with a real link type) DOES count.
 */
class ImpactNullLinkExclusionTest {

    private static final UncertaintyReadModel MODEL = new UncertaintyReadModel();

    @Test
    void nullDiscoveryLinkHopIsExcludedAndDoesNotFlipClean() {
        List<ImpactHop> hops = List.of(
                UncertaintyFixtures.nullDiscoveryHop("java.method:Miss", 1),
                UncertaintyFixtures.hop("java.method:E1", 1, "calls", Confidence.EXACT));
        UncertaintyBlock block = MODEL.composeImpactSubset(hops);
        assertThat(block.heuristicLinkCount()).isZero();
        assertThat(block.clean()).isTrue();
        assertThat(block.note()).isNull();
        // the unknown link type IS still named in reasonSummary (it tells WHICH edge kinds were traversed).
        assertThat(block.reasonSummary()).containsExactly("calls", "unknown");
    }

    @Test
    void realHeuristicHopDoesCount() {
        List<ImpactHop> hops = List.of(
                UncertaintyFixtures.hop("java.method:H1", 1, "calls", Confidence.HEURISTIC));
        UncertaintyBlock block = MODEL.composeImpactSubset(hops);
        assertThat(block.heuristicLinkCount()).isEqualTo(1);
        assertThat(block.clean()).isFalse();
    }

    @Test
    void onlyNullDiscoveryHopsYieldCleanSubset() {
        List<ImpactHop> hops = List.of(
                UncertaintyFixtures.nullDiscoveryHop("java.method:Miss1", 1),
                UncertaintyFixtures.nullDiscoveryHop("java.method:Miss2", 2));
        UncertaintyBlock block = MODEL.composeImpactSubset(hops);
        assertThat(block.heuristicLinkCount()).isZero();
        assertThat(block.clean()).isTrue();
    }
}
