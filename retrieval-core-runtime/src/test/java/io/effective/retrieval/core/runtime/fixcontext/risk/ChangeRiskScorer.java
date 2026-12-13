package io.effective.retrieval.core.runtime.fixcontext.risk;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Feature 153 — the PURE, deterministic, INTEGER change-risk scorer. No I/O, no state. Maps the four DISJOINT
 * feature groups (the FR-005a curves) to integer 0..100 sub-scores with CLOSED reason codes + missingEvidence,
 * then aggregates by MAX-OF-WEIGHTED-AXES (gate-2 C-1/C-2): per-axis weighted score
 * {@code min(100, axisScore × weight_bp / 10000)}; {@code overall = band(max)}; {@code dominantAxis} = the max
 * axis (tie order {@link ChangeRiskCodes#AXIS_ORDER}, first wins).
 *
 * <p><b>Uncertainty {@code u} (gate-2 C-1/C-3 + gate-3 I1):</b> derived from the caller+callee {@link Neighbor}
 * lists at EDGE IDENTITY ({@code targetId}), NOT by summing the {@code Uncertainty} scalar counts. The DISTINCT
 * uncertain-edge set = {HEURISTIC-confidence edges} ∪ {declaring-class-fallback callee edges} (these are 1:1 in
 * the corpus, so the union dedups them) ∪ {interface-ambiguity instances}. {@code UNRESOLVED_CANDIDATES} fires
 * ONLY for {@code candidateCount > 1} neighbors that are NOT already in that uncertain-edge set.
 */
public final class ChangeRiskScorer {

    // ===== honesty value sets (mirrors FixContextReadModel; namespaced strings only) =====
    static final String CONFIDENCE_EXACT = "EXACT";
    static final String CONFIDENCE_MANUAL = "MANUAL";
    static final String CONFIDENCE_HEURISTIC = "HEURISTIC";
    static final String STRATEGY_DECLARING_CLASS_FALLBACK = "declaring-class-fallback";

    // ===== band thresholds (FR-008; integer compares) =====
    static final int BAND_MEDIUM_FLOOR = 34;
    static final int BAND_HIGH_FLOOR = 67;

    /**
     * Inputs to the pure scorer — every field is already-projected 086 state (no graph reads here).
     *
     * @param callEvidenceCount   served coverage call-evidence count (testGap)
     * @param namingOnlyCount     served coverage naming-only count (testGap)
     * @param inboundCallerCount  PRE-CAP inbound {@code calls} count (blastRadius)
     * @param publicEntrypoint    subject/declaring-class is an entrypoint target (blastRadius +25)
     * @param persistedEntityMember declaring-class FQN matches a jpa.entity with maps_to (dataRisk)
     * @param deprecatedDeclaration subject carries a 0-hop has_risk → migration.risk edge (dataRisk)
     * @param callers             the caller {@link Neighbor} list (uncertainty u, edge identity)
     * @param callees             the callee {@link Neighbor} list (uncertainty u, edge identity)
     * @param interfaceAmbiguityCount the coverage view's interface-ambiguity count (uncertainty)
     */
    public record ScorerInputs(
            int callEvidenceCount,
            int namingOnlyCount,
            int inboundCallerCount,
            boolean publicEntrypoint,
            boolean persistedEntityMember,
            boolean deprecatedDeclaration,
            List<Neighbor> callers,
            List<Neighbor> callees,
            int interfaceAmbiguityCount
    ) {
        public ScorerInputs {
            callers = callers == null ? List.of() : List.copyOf(callers);
            callees = callees == null ? List.of() : List.copyOf(callees);
        }
    }

    /** Score a subject. Pure: identical inputs ⇒ {@code equals} {@link RiskBlock}. */
    public RiskBlock score(ScorerInputs in, ChangeRiskWeights weights, List<String> configWarnings) {
        SubScore testGap = testGap(in);
        SubScore blastRadius = blastRadius(in);
        SubScore dataRisk = dataRisk(in);
        SubScore uncertainty = uncertainty(in);
        List<SubScore> subScores = List.of(testGap, blastRadius, dataRisk, uncertainty);

        // max-of-weighted-axes (gate-2 C-1/C-2): weighted = min(100, score × w / 10000); overall = band(max);
        // dominantAxis = the max axis in the fixed tie order (first wins).
        int max = -1;
        String dominantAxis = ChangeRiskCodes.AXIS_TEST_GAP;
        for (SubScore sub : subScores) {
            int weighted = weighted(sub.score(), weights.forAxis(sub.name()));
            if (weighted > max) {
                max = weighted;
                dominantAxis = sub.name();
            }
        }
        RiskBlock.Overall overall = new RiskBlock.Overall(band(max), max);
        List<String> warnings = configWarnings == null ? List.of() : List.copyOf(configWarnings);
        return new RiskBlock(overall, dominantAxis, subScores, weights.asMap(), RiskBlock.BASIS, warnings);
    }

    private static int weighted(int score, int weightBp) {
        long weighted = (long) score * weightBp / ChangeRiskWeights.DEFAULT_WEIGHT_BP;
        return (int) Math.min(100L, weighted);
    }

    static String band(int score) {
        if (score >= BAND_HIGH_FLOOR) {
            return ChangeRiskCodes.BAND_HIGH;
        }
        if (score >= BAND_MEDIUM_FLOOR) {
            return ChangeRiskCodes.BAND_MEDIUM;
        }
        return ChangeRiskCodes.BAND_LOW;
    }

    // ===== testGap (FR-005a) =====

    private static SubScore testGap(ScorerInputs in) {
        // covered (regardless of call-edge confidence — all calls INFERRED) → 0, no reason.
        if (in.callEvidenceCount() > 0) {
            return subScore(ChangeRiskCodes.AXIS_TEST_GAP, 0, List.of());
        }
        if (in.namingOnlyCount() > 0) {
            return subScore(ChangeRiskCodes.AXIS_TEST_GAP, 25, List.of(ChangeRiskCodes.NAMING_ONLY_COVERAGE));
        }
        return subScore(ChangeRiskCodes.AXIS_TEST_GAP, 50, List.of(ChangeRiskCodes.NO_COVERING_TESTS));
    }

    // ===== blastRadius (FR-005a / FR-007; gate-3 C2 bucket curve) =====

    private static SubScore blastRadius(ScorerInputs in) {
        int base = blastBucket(in.inboundCallerCount());
        List<String> reasons = new ArrayList<>();
        if (base >= 50) { // MANY_CALLERS at bucket >= 50 (inbound >= 8)
            reasons.add(ChangeRiskCodes.MANY_CALLERS);
        }
        int score = base;
        if (in.publicEntrypoint()) {
            reasons.add(ChangeRiskCodes.PUBLIC_ENTRYPOINT);
            score = Math.min(100, score + 25); // +25 additive, capped at 100
        }
        return subScore(ChangeRiskCodes.AXIS_BLAST_RADIUS, score, reasons);
    }

    /** STRUCTURAL step curve (gate-3 C2): 0-1→0; 2-7→25; 8-24→50; 25-74→75; ≥75→100. */
    static int blastBucket(int inbound) {
        if (inbound >= 75) {
            return 100;
        }
        if (inbound >= 25) {
            return 75;
        }
        if (inbound >= 8) {
            return 50;
        }
        if (inbound >= 2) {
            return 25;
        }
        return 0;
    }

    // ===== dataRisk (FR-005a) =====

    private static SubScore dataRisk(ScorerInputs in) {
        boolean entity = in.persistedEntityMember();
        boolean deprecated = in.deprecatedDeclaration();
        List<String> reasons = new ArrayList<>();
        int score;
        if (entity && deprecated) {
            score = 75; // explicit combined (NOT additive — avoids implying a 100-certain write)
            reasons.add(ChangeRiskCodes.PERSISTED_ENTITY_MEMBER);
            reasons.add(ChangeRiskCodes.DEPRECATED_DECLARATION);
        } else if (entity) {
            score = 50;
            reasons.add(ChangeRiskCodes.PERSISTED_ENTITY_MEMBER);
        } else if (deprecated) {
            score = 50;
            reasons.add(ChangeRiskCodes.DEPRECATED_DECLARATION);
        } else {
            score = 0;
        }
        List<String> missing = (entity || deprecated)
                ? List.of()
                : List.of(ChangeRiskCodes.NO_PERSISTENCE_LINK);
        return new SubScore(ChangeRiskCodes.AXIS_DATA_RISK, score, band(score), reasons, missing);
    }

    // ===== uncertainty (FR-005a; gate-2 C-1/C-3 + gate-3 I1 distinct-edge union) =====

    private SubScore uncertainty(ScorerInputs in) {
        // Distinct uncertain-edge identities = {HEURISTIC edges} ∪ {declaring-class-fallback callee edges}.
        // Walk callers+callees; dedup by targetId so a HEURISTIC declaring-class-fallback callee counts ONCE.
        Set<String> uncertainEdges = new HashSet<>();
        for (Neighbor n : in.callers()) {
            if (CONFIDENCE_HEURISTIC.equals(n.confidence())) {
                uncertainEdges.add(n.targetId());
            }
        }
        for (Neighbor n : in.callees()) {
            if (CONFIDENCE_HEURISTIC.equals(n.confidence())
                    || STRATEGY_DECLARING_CLASS_FALLBACK.equals(n.resolutionStrategy())) {
                uncertainEdges.add(n.targetId());
            }
        }
        int interfaceAmbiguity = in.interfaceAmbiguityCount();
        int u = uncertainEdges.size() + interfaceAmbiguity;

        // UNRESOLVED_CANDIDATES: candidateCount>1 neighbors NOT already in the uncertain-edge set.
        boolean unresolvedDistinct = false;
        for (Neighbor n : concat(in.callers(), in.callees())) {
            if (n.candidateCount() != null && n.candidateCount() > 1
                    && !uncertainEdges.contains(n.targetId())) {
                unresolvedDistinct = true;
                break;
            }
        }

        int score = uncertaintyBucket(u);
        List<String> reasons = new ArrayList<>();
        if (u > 0) {
            reasons.add(ChangeRiskCodes.HEURISTIC_LINKS_ONLY);
        }
        if (unresolvedDistinct) {
            reasons.add(ChangeRiskCodes.UNRESOLVED_CANDIDATES);
        }
        if (interfaceAmbiguity > 0) {
            reasons.add(ChangeRiskCodes.INTERFACE_AMBIGUITY);
        }
        // no-exact-call-edges is ALWAYS present (corpus fact); no-churn-data ALWAYS present (no git history).
        List<String> missing = List.of(ChangeRiskCodes.NO_EXACT_CALL_EDGES, ChangeRiskCodes.NO_CHURN_DATA);
        return new SubScore(ChangeRiskCodes.AXIS_UNCERTAINTY, score, band(score), reasons, missing);
    }

    /** u-buckets (FR-005a): 0→0; 1-2→25; 3-9→50; 10-24→75; ≥25→100. */
    static int uncertaintyBucket(int u) {
        if (u >= 25) {
            return 100;
        }
        if (u >= 10) {
            return 75;
        }
        if (u >= 3) {
            return 50;
        }
        if (u >= 1) {
            return 25;
        }
        return 0;
    }

    private static SubScore subScore(String name, int score, List<String> reasons) {
        return new SubScore(name, score, band(score), reasons, List.of());
    }

    private static List<Neighbor> concat(List<Neighbor> a, List<Neighbor> b) {
        List<Neighbor> all = new ArrayList<>(a.size() + b.size());
        all.addAll(a);
        all.addAll(b);
        return all;
    }
}
