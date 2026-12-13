package io.effective.retrieval.core.runtime.fixcontext.risk;

import java.util.Set;

/**
 * Feature 181 — the NEW vocabulary the YAML rule engine adds on top of the CLOSED 153 sets in
 * {@link ChangeRiskCodes}: the CLOSED fact-name vocabulary a rule may reference ({@link #FACT_NAMES}), the
 * reserved-fact mechanism ({@link #RESERVED_FACTS} — currently empty, see feature 189), the boundary reason
 * code, and the three NEW config-diagnostic codes ({@link #NEW_DIAGNOSTIC_CODES}) that EXTEND the 153 closed
 * configWarnings set. Held as plain STRING constants (constitution I/II: closed Java enums are forbidden in
 * the cross-surface contract; the {@code .er/risk-rules.yaml} schema enumerates the same sets).
 */
public final class RiskRuleCodes {

    private RiskRuleCodes() {
    }

    // ===== the parameterized edge-count fact name (FR-004) =====
    public static final String FACT_EDGE_COUNT = "edgeCount";

    // ===== scalar/bool facts (FR-004) =====
    public static final String FACT_CALL_EVIDENCE_COUNT = "callEvidenceCount";
    public static final String FACT_NAMING_ONLY_COUNT = "namingOnlyCount";
    public static final String FACT_INBOUND_CALLER_COUNT = "inboundCallerCount";
    public static final String FACT_PUBLIC_ENTRYPOINT = "publicEntrypoint";
    public static final String FACT_PERSISTED_ENTITY_MEMBER = "persistedEntityMember";
    public static final String FACT_DEPRECATED_DECLARATION = "deprecatedDeclaration";
    public static final String FACT_UNCERTAINTY_UNIT_COUNT = "uncertaintyUnitCount";
    public static final String FACT_UNRESOLVED_DISTINCT_PRESENT = "unresolvedDistinctPresent";
    public static final String FACT_INTERFACE_AMBIGUITY_COUNT = "interfaceAmbiguityCount";

    /** Feature 189 (181-FU closed): the distinct-crossed-module count — evaluable, 155 crossModule semantics. */
    public static final String FACT_CROSSED_BOUNDARY_COUNT = "crossed_boundary_count";

    /** The CLOSED fact vocabulary a rule may reference (includes the {@code edgeCount} fn). */
    public static final Set<String> FACT_NAMES = Set.of(
            FACT_CALL_EVIDENCE_COUNT, FACT_NAMING_ONLY_COUNT, FACT_INBOUND_CALLER_COUNT,
            FACT_PUBLIC_ENTRYPOINT, FACT_PERSISTED_ENTITY_MEMBER, FACT_DEPRECATED_DECLARATION,
            FACT_UNCERTAINTY_UNIT_COUNT, FACT_UNRESOLVED_DISTINCT_PRESENT, FACT_INTERFACE_AMBIGUITY_COUNT,
            FACT_EDGE_COUNT, FACT_CROSSED_BOUNDARY_COUNT);

    /**
     * Facts declared but not yet computable; an ENABLED rule referencing one is rejected at load. EMPTY
     * since feature 189 computed {@code crossed_boundary_count} — the loader guard is retained (inert)
     * for future reserved facts.
     */
    public static final Set<String> RESERVED_FACTS = Set.of();

    /** The boundary reason code — exclusively the built-in {@code blastRadius.boundary} rule's code; never
     *  on DEFAULT output while that rule ships {@code enabled:false}. */
    public static final String CROSSED_MODULE_BOUNDARY = "CROSSED_MODULE_BOUNDARY";

    // ===== the 3 NEW diagnostic codes (extend the 153 closed configWarnings set; FR-011) =====
    public static final String INVALID_RULE = "riskRules.invalid_rule";
    public static final String UNKNOWN_EDGE_TYPE = "riskRules.unknown_edge_type";
    public static final String UNKNOWN_FACT = "riskRules.unknown_fact";

    /** The 3 NEW diagnostic codes; the updated {@code ChangeRiskClosedEnumTest} pins they appear ONLY on
     *  invalid-config paths, never on a default-rule output. */
    public static final Set<String> NEW_DIAGNOSTIC_CODES = Set.of(INVALID_RULE, UNKNOWN_EDGE_TYPE, UNKNOWN_FACT);

    /** The project reason-code namespace prefix (FR-010): a project rule emits ONLY {@code project.<id>} codes. */
    public static final String PROJECT_PREFIX = "project.";
}
