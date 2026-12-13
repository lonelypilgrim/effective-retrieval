package io.effective.retrieval.core.runtime.fixcontext.risk;

import java.util.List;
import java.util.Set;

/**
 * Feature 153 — the CLOSED code vocabularies for the change-risk block. These are the ONLY strings the scorer
 * may emit in {@link SubScore#reasons()} / {@link SubScore#missingEvidence()} and
 * {@link RiskBlock#configWarnings()}; a guard test ({@code ChangeRiskClosedEnumTest}) pins that no other string
 * ever escapes. Held as namespaced/plain STRING constants (constitution I/II: closed Java enums are forbidden
 * in the cross-surface contract; the schema enumerates the same sets).
 *
 * <p>Gate-2 C-2: the dataRisk "member of a persisted entity class" reason is {@link #PERSISTED_ENTITY_MEMBER}
 * (NOT {@code WRITES_TABLES} — the FQN-derive cannot prove a write at method level).
 */
public final class ChangeRiskCodes {

    private ChangeRiskCodes() {
    }

    // ===== axis names (the four disjoint sub-scores, in the fixed tie-break order) =====
    public static final String AXIS_TEST_GAP = "testGap";
    public static final String AXIS_BLAST_RADIUS = "blastRadius";
    public static final String AXIS_DATA_RISK = "dataRisk";
    public static final String AXIS_UNCERTAINTY = "uncertainty";

    /** Fixed axis order — drives {@code dominantAxis} tie-break (first wins) + deterministic sub-score order. */
    public static final List<String> AXIS_ORDER =
            List.of(AXIS_TEST_GAP, AXIS_BLAST_RADIUS, AXIS_DATA_RISK, AXIS_UNCERTAINTY);

    // ===== bands =====
    public static final String BAND_LOW = "low";
    public static final String BAND_MEDIUM = "medium";
    public static final String BAND_HIGH = "high";

    // ===== band thresholds (FR-008; integer compares) — the 153 default cutoffs (RiskRuleSet may override). =====
    public static final int BAND_MEDIUM_FLOOR = 34;
    public static final int BAND_HIGH_FLOOR = 67;

    // ===== reason codes (CLOSED enum, FR-005) =====
    public static final String NO_COVERING_TESTS = "NO_COVERING_TESTS";
    public static final String NAMING_ONLY_COVERAGE = "NAMING_ONLY_COVERAGE";
    public static final String MANY_CALLERS = "MANY_CALLERS";
    public static final String PUBLIC_ENTRYPOINT = "PUBLIC_ENTRYPOINT";
    public static final String PERSISTED_ENTITY_MEMBER = "PERSISTED_ENTITY_MEMBER";
    public static final String DEPRECATED_DECLARATION = "DEPRECATED_DECLARATION";
    public static final String HEURISTIC_LINKS_ONLY = "HEURISTIC_LINKS_ONLY";
    public static final String UNRESOLVED_CANDIDATES = "UNRESOLVED_CANDIDATES";
    public static final String INTERFACE_AMBIGUITY = "INTERFACE_AMBIGUITY";

    /** The CLOSED reason-code set (9 codes). */
    public static final Set<String> REASON_CODES = Set.of(
            NO_COVERING_TESTS, NAMING_ONLY_COVERAGE, MANY_CALLERS, PUBLIC_ENTRYPOINT,
            PERSISTED_ENTITY_MEMBER, DEPRECATED_DECLARATION, HEURISTIC_LINKS_ONLY,
            UNRESOLVED_CANDIDATES, INTERFACE_AMBIGUITY);

    // ===== missingEvidence codes (CLOSED enum, FR-006) =====
    public static final String NO_PERSISTENCE_LINK = "no-persistence-link";
    public static final String NO_CHURN_DATA = "no-churn-data";
    public static final String NO_EXACT_CALL_EDGES = "no-exact-call-edges";

    /** The CLOSED missingEvidence set (3 codes). */
    public static final Set<String> MISSING_EVIDENCE_CODES =
            Set.of(NO_PERSISTENCE_LINK, NO_CHURN_DATA, NO_EXACT_CALL_EDGES);

    // ===== configWarnings codes (CLOSED enum, gate-2 C-4) =====
    public static final String MALFORMED_SETTINGS = "changeRisk.malformed_settings";
    public static final String UNKNOWN_KEY = "changeRisk.unknown_key";

    /** The CLOSED configWarnings set (2 codes). */
    public static final Set<String> CONFIG_WARNING_CODES = Set.of(MALFORMED_SETTINGS, UNKNOWN_KEY);
}
