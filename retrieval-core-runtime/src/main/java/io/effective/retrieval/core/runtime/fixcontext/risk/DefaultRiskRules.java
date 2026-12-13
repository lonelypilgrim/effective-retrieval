package io.effective.retrieval.core.runtime.fixcontext.risk;

import io.effective.retrieval.core.runtime.fixcontext.risk.RiskRule.Bucket;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskRule.Condition;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskRule.Op;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskRule.Score;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskRule.ScoreDelta;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskRule.Step;
import java.util.List;

/**
 * Feature 181 — the built-in DEFAULT risk rules, encoded in-code so it requires no resource I/O. These
 * reproduce feature 153's {@code ChangeRiskScorer} signal set BYTE-EXACTLY (asserted by
 * {@code DefaultRiskRulesParityTest} against the test-scope {@code ChangeRiskScorer} oracle). The reviewable
 * parity artifact is {@code specs/181-yaml-risk-rules/contracts/default-risk-rules.yaml}; this Java encoding is
 * the SHIPPED source of truth (the parity test pins equivalence). Generic, not corpus-specific — the same
 * structurally-justified 153 constants.
 */
public final class DefaultRiskRules {

    private DefaultRiskRules() {
    }

    /** The complete default rule set, in evaluation/declaration order. */
    public static final List<RiskRule> RULES = List.of(
            // ===== testGap (3 mutually-exclusive states; scorer.testGap) =====
            new RiskRule("testGap.covered", ChangeRiskCodes.AXIS_TEST_GAP,
                    List.of(cond(RiskRuleCodes.FACT_CALL_EVIDENCE_COUNT, Op.GT, 0)),
                    new Score(0), null, List.of(), true),
            new RiskRule("testGap.namingOnly", ChangeRiskCodes.AXIS_TEST_GAP,
                    List.of(cond(RiskRuleCodes.FACT_CALL_EVIDENCE_COUNT, Op.EQ, 0),
                            cond(RiskRuleCodes.FACT_NAMING_ONLY_COUNT, Op.GT, 0)),
                    new Score(25), ChangeRiskCodes.NAMING_ONLY_COVERAGE, List.of(), true),
            new RiskRule("testGap.none", ChangeRiskCodes.AXIS_TEST_GAP,
                    List.of(cond(RiskRuleCodes.FACT_CALL_EVIDENCE_COUNT, Op.EQ, 0),
                            cond(RiskRuleCodes.FACT_NAMING_ONLY_COUNT, Op.EQ, 0)),
                    new Score(50), ChangeRiskCodes.NO_COVERING_TESTS, List.of(), true),

            // ===== blastRadius (bucket curve + reason-only MANY_CALLERS + additive PUBLIC_ENTRYPOINT) =====
            new RiskRule("blastRadius.callers", ChangeRiskCodes.AXIS_BLAST_RADIUS,
                    List.of(),
                    new Bucket(RiskRuleCodes.FACT_INBOUND_CALLER_COUNT, List.of(
                            new Step(0, 0), new Step(2, 25), new Step(8, 50),
                            new Step(25, 75), new Step(75, 100))),
                    null, List.of(), true),
            new RiskRule("blastRadius.manyCallers", ChangeRiskCodes.AXIS_BLAST_RADIUS,
                    List.of(cond(RiskRuleCodes.FACT_INBOUND_CALLER_COUNT, Op.GE, 8)),
                    new Score(0), ChangeRiskCodes.MANY_CALLERS, List.of(), true),
            new RiskRule("blastRadius.publicEntrypoint", ChangeRiskCodes.AXIS_BLAST_RADIUS,
                    List.of(cond(RiskRuleCodes.FACT_PUBLIC_ENTRYPOINT, Op.EQ, Boolean.TRUE)),
                    new ScoreDelta(25), ChangeRiskCodes.PUBLIC_ENTRYPOINT, List.of(), true),
            // The fact is COMPUTED since feature 189, but the default slot stays enabled:false/ScoreDelta(0)
            // (153 byte-parity + zero served drift); flipping it ON is a separate drift-justified decision.
            new RiskRule("blastRadius.boundary", ChangeRiskCodes.AXIS_BLAST_RADIUS,
                    List.of(new Condition(RiskRuleCodes.FACT_CROSSED_BOUNDARY_COUNT, null, Op.GT, 0)),
                    new ScoreDelta(0), RiskRuleCodes.CROSSED_MODULE_BOUNDARY, List.of(), false),

            // ===== dataRisk (4 combinations; max-compose yields entity&deprecated -> 75 with BOTH codes) =====
            new RiskRule("dataRisk.entity", ChangeRiskCodes.AXIS_DATA_RISK,
                    List.of(cond(RiskRuleCodes.FACT_PERSISTED_ENTITY_MEMBER, Op.EQ, Boolean.TRUE)),
                    new Score(50), ChangeRiskCodes.PERSISTED_ENTITY_MEMBER, List.of(), true),
            new RiskRule("dataRisk.deprecated", ChangeRiskCodes.AXIS_DATA_RISK,
                    List.of(cond(RiskRuleCodes.FACT_DEPRECATED_DECLARATION, Op.EQ, Boolean.TRUE)),
                    new Score(50), ChangeRiskCodes.DEPRECATED_DECLARATION, List.of(), true),
            new RiskRule("dataRisk.entityAndDeprecated", ChangeRiskCodes.AXIS_DATA_RISK,
                    List.of(cond(RiskRuleCodes.FACT_PERSISTED_ENTITY_MEMBER, Op.EQ, Boolean.TRUE),
                            cond(RiskRuleCodes.FACT_DEPRECATED_DECLARATION, Op.EQ, Boolean.TRUE)),
                    new Score(75), null, List.of(), true),
            new RiskRule("dataRisk.clean", ChangeRiskCodes.AXIS_DATA_RISK,
                    List.of(cond(RiskRuleCodes.FACT_PERSISTED_ENTITY_MEMBER, Op.EQ, Boolean.FALSE),
                            cond(RiskRuleCodes.FACT_DEPRECATED_DECLARATION, Op.EQ, Boolean.FALSE)),
                    new Score(0), null, List.of(ChangeRiskCodes.NO_PERSISTENCE_LINK), true),

            // ===== uncertainty (bucket on the DERIVED uncertaintyUnitCount + reason-only + always-missing) =====
            new RiskRule("uncertainty.units", ChangeRiskCodes.AXIS_UNCERTAINTY,
                    List.of(),
                    new Bucket(RiskRuleCodes.FACT_UNCERTAINTY_UNIT_COUNT, List.of(
                            new Step(0, 0), new Step(1, 25), new Step(3, 50),
                            new Step(10, 75), new Step(25, 100))),
                    null, List.of(), true),
            new RiskRule("uncertainty.heuristic", ChangeRiskCodes.AXIS_UNCERTAINTY,
                    List.of(cond(RiskRuleCodes.FACT_UNCERTAINTY_UNIT_COUNT, Op.GT, 0)),
                    new Score(0), ChangeRiskCodes.HEURISTIC_LINKS_ONLY, List.of(), true),
            new RiskRule("uncertainty.unresolved", ChangeRiskCodes.AXIS_UNCERTAINTY,
                    List.of(cond(RiskRuleCodes.FACT_UNRESOLVED_DISTINCT_PRESENT, Op.EQ, Boolean.TRUE)),
                    new Score(0), ChangeRiskCodes.UNRESOLVED_CANDIDATES, List.of(), true),
            new RiskRule("uncertainty.interface", ChangeRiskCodes.AXIS_UNCERTAINTY,
                    List.of(cond(RiskRuleCodes.FACT_INTERFACE_AMBIGUITY_COUNT, Op.GT, 0)),
                    new Score(0), ChangeRiskCodes.INTERFACE_AMBIGUITY, List.of(), true),
            new RiskRule("uncertainty.alwaysMissing", ChangeRiskCodes.AXIS_UNCERTAINTY,
                    List.of(),
                    new Score(0), null,
                    List.of(ChangeRiskCodes.NO_EXACT_CALL_EDGES, ChangeRiskCodes.NO_CHURN_DATA), true));

    private static Condition cond(String fact, Op op, Object operand) {
        return new Condition(fact, null, op, operand);
    }
}
