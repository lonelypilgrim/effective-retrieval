package io.effective.retrieval.core.runtime.explain;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * CG3 (275, Phase 8 / FR-013 / SC-005) — must-stay-INERT assertions for the confidence consumers that the
 * reuse-EXACT decision keeps unchanged. Because CG3 reuses the existing {@code EXACT} value (no new enum
 * constant), every {@code Confidence} switch already has a defined EXACT arm and the throwing string-precedence
 * map already knows {@code "EXACT"}. A NEW constant would have broken these at compile time / thrown at runtime;
 * these tests document why reuse-EXACT is inert here.
 */
class CallsBandInertConsumersTest {

    @Test
    void confidenceBandsPrecedenceKnowsExactAndDoesNotThrow() {
        // F5: ConfidenceBands.precedence(String) THROWS on an unknown band. "EXACT" is a KNOWN band (=3),
        // so a bytecode-confirmed calls edge's confidence flows through the explain precedence map without a
        // throw — the reuse-EXACT decision is exactly why this stays safe.
        assertThat(ConfidenceBands.weakest(List.of("EXACT"))).isEqualTo("EXACT");
        assertThat(ConfidenceBands.weakest(List.of("EXACT", "HEURISTIC"))).isEqualTo("HEURISTIC");
        // EXACT outranks INFERRED in the precedence map (3 > 2): a confirmed calls edge is more trusted than
        // a heuristic/inferred one wherever explain banding applies.
        assertThat(ConfidenceBands.weakest(List.of("EXACT", "INFERRED"))).isEqualTo("INFERRED");
    }

    @Test
    void exactRanksAboveInferredAndHeuristicInTheEnumWeight() {
        // The Confidence.weight() backing used by the per-band-switch-free consumers (FlowExplanationEngine
        // minScore filter, GraphProjection cluster weight): EXACT(1.0) >= INFERRED(0.85) > HEURISTIC(0.55).
        // A confirmed calls edge therefore passes any threshold an INFERRED edge passed (no hop newly dropped)
        // and contributes a >= weight in cluster projection — inert for non-confirmed edges, higher for confirmed.
        assertThat(Confidence.EXACT.weight()).isGreaterThanOrEqualTo(Confidence.INFERRED.weight());
        assertThat(Confidence.INFERRED.weight()).isGreaterThan(Confidence.HEURISTIC.weight());
        assertThat(Confidence.EXACT.weight()).isEqualTo(1.0);
    }

    @Test
    void everyConfidenceConstantIsHandledSoNoDefaultSwitchCanThrowOnConfirmedCalls() {
        // The no-default exhaustive switches CG3 relies on staying inert — NegativeConstraintsReadModel
        // (weight/bandOrdinal), RetrievalService.confidenceWeight, Link.precedence, ConfidenceBand.fromConfidence
        // — are all over the full Confidence enum. Reusing EXACT (no new constant) means each already has a
        // defined arm for a bytecode-confirmed calls edge; a NEW constant would have broken them at compile time.
        // This asserts the enum domain is exactly {EXACT, MANUAL, INFERRED, HEURISTIC} (the closed set those
        // switches enumerate) so the inert claim is anchored to the actual enum, not an assumption.
        assertThat(Confidence.values())
                .containsExactlyInAnyOrder(Confidence.EXACT, Confidence.MANUAL, Confidence.INFERRED,
                        Confidence.HEURISTIC);
        // EXACT is the top non-MANUAL trust band by weight — the property those weight-based consumers read.
        for (Confidence c : Confidence.values()) {
            if (c != Confidence.EXACT && c != Confidence.MANUAL) {
                assertThat(Confidence.EXACT.weight()).isGreaterThan(c.weight());
            }
        }
    }
}
