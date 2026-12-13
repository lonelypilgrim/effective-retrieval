package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ImpactHop;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CG2 (Feature 274, D4): {@link ImpactTraversalResult} gains additive last-position {@code budgetExhausted}
 * + {@code nodesVisited} (mirroring the {@code PathSearchResult} bound surface) so the impact lane can
 * truncate honestly (FR-008/FR-008a). DTO-shape only — the cutoff-integration assertion is co-located with
 * the impact wiring (Phase 5). The legacy 2-arg constructor stays back-compatible.
 */
class ImpactTraversalResultTest {

    @Test
    void additiveBudgetFieldsRoundTrip() {
        ImpactHop hop = new ImpactHop("a:1", "java.method", "m", 1, "calls", null, Confidence.INFERRED);

        ImpactTraversalResult result = new ImpactTraversalResult(List.of(hop), true, true, 42);

        assertThat(result.hops()).containsExactly(hop);
        assertThat(result.cycleDetected()).isTrue();
        assertThat(result.budgetExhausted()).isTrue();
        assertThat(result.nodesVisited()).isEqualTo(42);
    }

    @Test
    void legacyTwoArgConstructorDefaultsBudgetFieldsSafe() {
        ImpactTraversalResult result = new ImpactTraversalResult(List.of(), false);

        assertThat(result.budgetExhausted()).isFalse();
        assertThat(result.nodesVisited()).isEqualTo(0);
        assertThat(result.leafRows()).isEmpty();
    }

    /** Feature 492 (research R4): {@code leafRows} is last-position; the 4-arg constructor gives an empty set. */
    @Test
    void leafRowsIsAdditiveAndCopied() {
        java.util.Set<String> raw = new java.util.HashSet<>(java.util.Set.of("a:1"));
        ImpactTraversalResult result = new ImpactTraversalResult(List.of(), false, false, 3, raw);
        raw.add("a:2");

        assertThat(result.leafRows()).containsExactly("a:1");
        assertThat(new ImpactTraversalResult(List.of(), false, true, 3).leafRows()).isEmpty();
        assertThat(new ImpactTraversalResult(List.of(), false, false, 0, null).leafRows()).isEmpty();
    }

    /** Feature 512 (FR-003): {@code depthFrontier} is last-position, copied, and empty from every older form. */
    @Test
    void depthFrontierIsAdditiveAndCopied() {
        java.util.Set<String> raw = new java.util.HashSet<>(java.util.Set.of("java.class:com.acme.A"));
        ImpactTraversalResult result = new ImpactTraversalResult(List.of(), false, false, 3, java.util.Set.of(), raw);
        raw.add("java.class:com.acme.B");

        assertThat(result.depthFrontier()).containsExactly("java.class:com.acme.A");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> result.depthFrontier().add("x"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(new ImpactTraversalResult(List.of(), false, false, 3, java.util.Set.of("a:1")).depthFrontier())
                .isEmpty();
        assertThat(new ImpactTraversalResult(List.of(), false, true, 3).depthFrontier()).isEmpty();
        assertThat(new ImpactTraversalResult(List.of(), false).depthFrontier()).isEmpty();
        assertThat(new ImpactTraversalResult(List.of(), false, false, 0, null, null).depthFrontier()).isEmpty();
    }
}
