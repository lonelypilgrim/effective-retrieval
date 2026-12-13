package io.effective.retrieval.core.runtime.fixcontext.risk;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 181 — the bounded, deterministic, integer-only rule evaluator + the engine-owned composition algebra
 * (parameterized ONLY by the YAML weights + band cutoffs in {@link RiskRuleSet}). NON-Turing-complete: it
 * selects/compares derived {@link RiskFacts} and emits scores/codes; it never computes facts.
 *
 * <p><b>Composition (FR-003/FR-008, ported verbatim from the 153 scorer):</b>
 * <ul>
 *   <li>Per axis (rules in declaration order): fire ALL rules whose AND-ed conditions match; axis raw =
 *       {@code min(100, max(fired score|bucket) + Σ fired scoreDelta)}; reason codes + missingEvidence codes
 *       attach in fired declaration order (deduped, first-wins).</li>
 *   <li>Overall = {@code band(max over axes of min(100, axisScore × weight_bp / 10000))}.</li>
 *   <li>{@code dominantAxis} = the max axis in the fixed tie order {@link ChangeRiskCodes#AXIS_ORDER} then any
 *       project axes in declaration order (first wins).</li>
 * </ul>
 * Order-independent by construction (max/sum-then-cap); identical facts + identical rule set ⇒ {@code equals}
 * {@link RiskBlock} regardless of rule insertion order (FR-013).
 */
public final class RiskRuleEngine {

    public RiskBlock evaluate(RiskFacts facts, RiskRuleSet ruleSet) {
        // 0) Canonicalize the rule order so the output is INSERTION-ORDER-INDEPENDENT (FR-013): defaults in
        // their fixed declaration order, then project-only rules sorted by id. The reason-code attach order
        // within an axis (FR-010 "declaration order") is thus stable regardless of how the list was built.
        List<RiskRule> rules = canonicalOrder(ruleSet.rules());

        // 1) Determine the axis order: the four canonical axes, then any project axes in declaration order.
        List<String> axisOrder = new ArrayList<>(ChangeRiskCodes.AXIS_ORDER);
        for (RiskRule rule : rules) {
            if (!axisOrder.contains(rule.axis())) {
                axisOrder.add(rule.axis());
            }
        }

        // 2) Evaluate each axis.
        Map<String, AxisAccumulator> byAxis = new LinkedHashMap<>();
        for (String axis : axisOrder) {
            byAxis.put(axis, new AxisAccumulator());
        }
        for (RiskRule rule : rules) {
            if (!rule.enabled() || !matches(rule, facts)) {
                continue;
            }
            AxisAccumulator acc = byAxis.get(rule.axis());
            if (acc == null) {
                continue; // unknown axis (should not happen — every axis was pre-seeded)
            }
            applyOutcome(acc, rule.outcome(), facts);
            if (rule.reasonCode() != null && !rule.reasonCode().isBlank()) {
                acc.addReason(rule.reasonCode());
            }
            for (String missing : rule.missingEvidenceCodes()) {
                acc.addMissing(missing);
            }
        }

        // 3) Build the sub-scores in axis order.
        int mediumFloor = ruleSet.mediumFloor();
        int highFloor = ruleSet.highFloor();
        List<SubScore> subScores = new ArrayList<>(axisOrder.size());
        for (String axis : axisOrder) {
            AxisAccumulator acc = byAxis.get(axis);
            int score = acc.axisScore();
            subScores.add(new SubScore(axis, score, band(score, mediumFloor, highFloor),
                    acc.reasons(), acc.missing()));
        }

        // 4) Overall = band(max over weighted axis scores); dominantAxis = the max axis (first wins, axis order).
        ChangeRiskWeights weights = ruleSet.weights();
        int max = -1;
        String dominantAxis = axisOrder.isEmpty() ? ChangeRiskCodes.AXIS_TEST_GAP : axisOrder.get(0);
        for (SubScore sub : subScores) {
            int weighted = weighted(sub.score(), weights.forAxis(sub.name()));
            if (weighted > max) {
                max = weighted;
                dominantAxis = sub.name();
            }
        }
        if (max < 0) {
            max = 0;
        }
        RiskBlock.Overall overall = new RiskBlock.Overall(band(max, mediumFloor, highFloor), max);
        return new RiskBlock(overall, dominantAxis, subScores, weights.asMap(), RiskBlock.BASIS, List.of());
    }

    /**
     * Canonical, insertion-order-independent rule order: each default rule keeps its fixed position in
     * {@link DefaultRiskRules#RULES}; project-only rules sort AFTER all defaults, by {@code id}. This makes the
     * reason-code attach order within an axis stable regardless of how the {@link RiskRuleSet} list was built.
     */
    private static List<RiskRule> canonicalOrder(List<RiskRule> rules) {
        Map<String, Integer> defaultIndex = new LinkedHashMap<>();
        for (int i = 0; i < DefaultRiskRules.RULES.size(); i++) {
            defaultIndex.put(DefaultRiskRules.RULES.get(i).id(), i);
        }
        int afterDefaults = DefaultRiskRules.RULES.size();
        List<RiskRule> sorted = new ArrayList<>(rules);
        sorted.sort((a, b) -> {
            int ka = defaultIndex.getOrDefault(a.id(), afterDefaults);
            int kb = defaultIndex.getOrDefault(b.id(), afterDefaults);
            if (ka != kb) {
                return Integer.compare(ka, kb);
            }
            return a.id().compareTo(b.id()); // both project-only (or equal default index) → by id
        });
        return sorted;
    }

    private static boolean matches(RiskRule rule, RiskFacts facts) {
        for (RiskRule.Condition condition : rule.conditions()) {
            if (!matches(condition, facts)) {
                return false;
            }
        }
        return true;
    }

    private static boolean matches(RiskRule.Condition condition, RiskFacts facts) {
        long actual = facts.value(condition.fact(), condition.edgeType());
        long operand = toLong(condition.operand());
        return switch (condition.op()) {
            case GT -> actual > operand;
            case GE -> actual >= operand;
            case EQ -> actual == operand;
            case LT -> actual < operand;
            case LE -> actual <= operand;
        };
    }

    private static long toLong(Object operand) {
        if (operand instanceof Boolean b) {
            return b ? 1L : 0L;
        }
        if (operand instanceof Number n) {
            return n.longValue();
        }
        return 0L;
    }

    private static void applyOutcome(AxisAccumulator acc, RiskRule.Outcome outcome, RiskFacts facts) {
        if (outcome instanceof RiskRule.Score s) {
            acc.offerScore(s.value());
        } else if (outcome instanceof RiskRule.Bucket bucket) {
            acc.offerScore(bucketScore(bucket, facts));
        } else if (outcome instanceof RiskRule.ScoreDelta d) {
            acc.addDelta(d.delta());
        }
    }

    /** Highest matching {@code ge} threshold wins (the 153 {@code >=}-cascade in blastBucket/uncertaintyBucket). */
    private static int bucketScore(RiskRule.Bucket bucket, RiskFacts facts) {
        long value = facts.value(bucket.fact(), null);
        int score = 0;
        int bestThreshold = Integer.MIN_VALUE;
        for (RiskRule.Step step : bucket.steps()) {
            if (value >= step.thresholdInclusive() && step.thresholdInclusive() >= bestThreshold) {
                bestThreshold = step.thresholdInclusive();
                score = step.score();
            }
        }
        return score;
    }

    private static int weighted(int score, int weightBp) {
        long weighted = (long) score * weightBp / ChangeRiskWeights.DEFAULT_WEIGHT_BP;
        return (int) Math.min(100L, weighted);
    }

    private static String band(int score, int mediumFloor, int highFloor) {
        if (score >= highFloor) {
            return ChangeRiskCodes.BAND_HIGH;
        }
        if (score >= mediumFloor) {
            return ChangeRiskCodes.BAND_MEDIUM;
        }
        return ChangeRiskCodes.BAND_LOW;
    }

    /** Per-axis accumulation: max of fired score/bucket, sum of fired scoreDelta, deduped ordered codes. */
    private static final class AxisAccumulator {
        private int maxScore = 0;
        private boolean anyScore = false;
        private int deltaSum = 0;
        private final List<String> reasons = new ArrayList<>();
        private final List<String> missing = new ArrayList<>();

        void offerScore(int score) {
            anyScore = true;
            maxScore = Math.max(maxScore, score);
        }

        void addDelta(int delta) {
            deltaSum += delta;
        }

        void addReason(String code) {
            if (!reasons.contains(code)) {
                reasons.add(code);
            }
        }

        void addMissing(String code) {
            if (!missing.contains(code)) {
                missing.add(code);
            }
        }

        int axisScore() {
            int base = anyScore ? maxScore : 0;
            return Math.min(100, base + deltaSum);
        }

        List<String> reasons() {
            return List.copyOf(reasons);
        }

        List<String> missing() {
            return List.copyOf(missing);
        }
    }
}
