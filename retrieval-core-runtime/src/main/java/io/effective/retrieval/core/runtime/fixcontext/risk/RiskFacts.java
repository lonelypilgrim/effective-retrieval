package io.effective.retrieval.core.runtime.fixcontext.risk;

import java.util.Map;

/**
 * Feature 181 — the CLOSED bundle of engine-derived scalar facts a rule may reference (FR-003). Produced by
 * {@link RiskFactProvider}; the dedup/set-union ({@code uncertaintyUnitCount}) and the relational
 * {@code unresolvedDistinctPresent} predicate are computed in engine Java and are NOT rule-expressible.
 * {@code edgeCounts} carries pre-derived incident-edge counts keyed by the (already 178-validated) edge type;
 * a rule's {@code edgeCount("<type>")} fact resolves against this map (absent → 0).
 *
 * <p>{@code crossed_boundary_count} (feature 189, closing 181-FU) is the distinct-crossed-module count over
 * the subject's bounded {@code calls} caller+callee neighbors — semantically identical to the feature-155
 * {@code FixContextReadModel.crossModule} projection's {@code distinctModules} size. An order-free scalar
 * (no map → no {@code Map.copyOf} determinism interaction).
 */
public record RiskFacts(
        int callEvidenceCount,
        int namingOnlyCount,
        int inboundCallerCount,
        boolean publicEntrypoint,
        boolean persistedEntityMember,
        boolean deprecatedDeclaration,
        int uncertaintyUnitCount,
        boolean unresolvedDistinctPresent,
        int interfaceAmbiguityCount,
        int crossedBoundaryCount,
        Map<String, Integer> edgeCounts
) {
    public RiskFacts {
        edgeCounts = edgeCounts == null ? Map.of() : Map.copyOf(edgeCounts);
    }

    /**
     * Resolve a fact to a {@code long} (count facts) or {@code 0/1} (bool facts). For {@code edgeCount}, the
     * {@code edgeTypeOperand} names the (validated) edge type.
     */
    public long value(String fact, String edgeTypeOperand) {
        return switch (fact) {
            case RiskRuleCodes.FACT_CALL_EVIDENCE_COUNT -> callEvidenceCount;
            case RiskRuleCodes.FACT_NAMING_ONLY_COUNT -> namingOnlyCount;
            case RiskRuleCodes.FACT_INBOUND_CALLER_COUNT -> inboundCallerCount;
            case RiskRuleCodes.FACT_PUBLIC_ENTRYPOINT -> publicEntrypoint ? 1L : 0L;
            case RiskRuleCodes.FACT_PERSISTED_ENTITY_MEMBER -> persistedEntityMember ? 1L : 0L;
            case RiskRuleCodes.FACT_DEPRECATED_DECLARATION -> deprecatedDeclaration ? 1L : 0L;
            case RiskRuleCodes.FACT_UNCERTAINTY_UNIT_COUNT -> uncertaintyUnitCount;
            case RiskRuleCodes.FACT_UNRESOLVED_DISTINCT_PRESENT -> unresolvedDistinctPresent ? 1L : 0L;
            case RiskRuleCodes.FACT_INTERFACE_AMBIGUITY_COUNT -> interfaceAmbiguityCount;
            case RiskRuleCodes.FACT_EDGE_COUNT -> edgeCounts.getOrDefault(edgeTypeOperand, 0);
            case RiskRuleCodes.FACT_CROSSED_BOUNDARY_COUNT -> crossedBoundaryCount;
            default -> 0L;
        };
    }
}
