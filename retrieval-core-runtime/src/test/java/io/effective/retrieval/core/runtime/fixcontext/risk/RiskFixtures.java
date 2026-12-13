package io.effective.retrieval.core.runtime.fixcontext.risk;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskScorer.ScorerInputs;
import java.util.ArrayList;
import java.util.List;

/** Feature 153 scorer test fixtures — synthetic {@link Neighbor}s + {@link ScorerInputs} builders. */
final class RiskFixtures {

    private RiskFixtures() {
    }

    static Neighbor inferred(String id) {
        return new Neighbor(id, "java.method", id, "INFERRED", "exact-member", 1, false);
    }

    static Neighbor exact(String id) {
        return new Neighbor(id, "java.method", id, "EXACT", "exact-member", 1, false);
    }

    /** A HEURISTIC declaring-class-fallback callee — both signals on ONE edge (the C1 dedup probe). */
    static Neighbor heuristicDcf(String id) {
        return new Neighbor(id, "java.method", id, "HEURISTIC", "declaring-class-fallback", 1, false);
    }

    /** An INFERRED neighbor with candidateCount>1 that is NOT a heuristic/dcf edge. */
    static Neighbor multiCandidate(String id) {
        return new Neighbor(id, "java.method", id, "INFERRED", "single-implementor-interface", 3, false);
    }

    /** N distinct INFERRED single-candidate callers (a clean inbound count). */
    static List<Neighbor> inferredCallers(int n) {
        List<Neighbor> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(inferred("java.method:caller#m" + i));
        }
        return out;
    }

    /** A clean-chain inputs builder (covered, the given inbound count, not an entity, all-INFERRED callees). */
    static ScorerInputs clean(int inbound) {
        return new ScorerInputs(1, 0, inbound, false, false, false,
                inferredCallers(inbound), List.of(inferred("java.method:callee#c0")), 0);
    }
}
