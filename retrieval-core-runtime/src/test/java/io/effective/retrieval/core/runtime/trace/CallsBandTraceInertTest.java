package io.effective.retrieval.core.runtime.trace;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * CG3 (275, Phase 8 / FR-013 / SC-005, blast rows F2/F3) — must-stay-INERT for the trace/flow confidence
 * summary. {@link TraceResponseConfidence} buckets hops into a fixed 4-band list that already includes EXACT;
 * a bytecode-confirmed (EXACT) {@code calls} hop counts in the EXACT band with NO throw and NO change to the
 * heuristic/inferred band counts. The reuse-EXACT decision (no new constant) is exactly why this exhaustive
 * banding stays inert.
 */
class CallsBandTraceInertTest {

    private static TraceHop hop(String id, String linkType, Confidence confidence) {
        return new TraceHop(id, "java.method", linkType, "java-source", "X.java", 1, 1, "reason", confidence);
    }

    @Test
    void heuristicAndInferredBandCountsAreUnchangedWhenAConfirmedCallsHopIsPresent() {
        // Baseline: one INFERRED calls hop + one HEURISTIC calls hop.
        TraceResponseConfidence baseline = TraceResponseConfidence.from(List.of(
                hop("java.method:org.x.A#m()", "calls", Confidence.INFERRED),
                hop("java.method:org.x.B#n()", "calls", Confidence.HEURISTIC)));
        assertThat(baseline.countsByBand().get("INFERRED")).isEqualTo(1);
        assertThat(baseline.countsByBand().get("HEURISTIC")).isEqualTo(1);

        // Adding a bytecode-confirmed (EXACT) calls hop counts in the EXACT band WITHOUT perturbing the
        // INFERRED/HEURISTIC counts and without throwing — the confirmed edge is the only thing that moves.
        TraceResponseConfidence withConfirmed = TraceResponseConfidence.from(List.of(
                hop("java.method:org.x.A#m()", "calls", Confidence.INFERRED),
                hop("java.method:org.x.B#n()", "calls", Confidence.HEURISTIC),
                hop("java.method:org.x.C#o()", "calls", Confidence.EXACT)));
        assertThat(withConfirmed.countsByBand().get("INFERRED")).isEqualTo(1);
        assertThat(withConfirmed.countsByBand().get("HEURISTIC")).isEqualTo(1);
        assertThat(withConfirmed.countsByBand().get("EXACT")).isEqualTo(1);
        assertThat(withConfirmed.highest()).isEqualTo(Confidence.EXACT);
        assertThat(withConfirmed.lowest()).isEqualTo(Confidence.HEURISTIC);
    }
}
