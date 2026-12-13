package io.effective.retrieval.core.runtime.fixcontext.risk;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Feature 181 — the effective merged rule set: the always-present built-in defaults MERGED with the optional
 * {@code .er/risk-rules.yaml} project rules (FR-010). Carries the effective per-axis {@link ChangeRiskWeights}
 * and the band cutoffs {@code [mediumFloor, highFloor]}.
 *
 * <p>Merge precedence is by {@code id}: a project rule whose {@code id} matches a default OVERRIDES that
 * default's parameters in place (preserving the default's declaration position); project-only rules append in
 * file order. Evaluation order = defaults (fixed order, with overrides applied in place) then project-only
 * rules; the engine's max/sum-then-cap composition is order-independent, so order affects only the reason-code
 * attach order within an axis (FR-010/FR-013).
 */
public record RiskRuleSet(List<RiskRule> rules, ChangeRiskWeights weights, List<Integer> bandCutoffs) {

    /** The 153 band floors [medium, high] = [34, 67]. */
    public static final List<Integer> DEFAULT_BAND_CUTOFFS =
            List.of(ChangeRiskCodes.BAND_MEDIUM_FLOOR, ChangeRiskCodes.BAND_HIGH_FLOOR);

    public RiskRuleSet {
        rules = rules == null ? List.of() : List.copyOf(rules);
        weights = weights == null ? ChangeRiskWeights.DEFAULT : weights;
        bandCutoffs = bandCutoffs == null ? DEFAULT_BAND_CUTOFFS : List.copyOf(bandCutoffs);
    }

    /** The all-defaults set (no project config). */
    public static RiskRuleSet defaults() {
        return new RiskRuleSet(DefaultRiskRules.RULES, ChangeRiskWeights.DEFAULT, DEFAULT_BAND_CUTOFFS);
    }

    public int mediumFloor() {
        return bandCutoffs.get(0);
    }

    public int highFloor() {
        return bandCutoffs.get(1);
    }

    /**
     * Merge built-in defaults with project rules by {@code id}. A project rule whose {@code id} matches a
     * default replaces that default in place; project-only rules append in file order.
     */
    public static List<RiskRule> merge(List<RiskRule> defaults, List<RiskRule> projectRules) {
        if (projectRules == null || projectRules.isEmpty()) {
            return List.copyOf(defaults);
        }
        Map<String, RiskRule> byId = new LinkedHashMap<>();
        for (RiskRule rule : defaults) {
            byId.put(rule.id(), rule);
        }
        List<RiskRule> appended = new ArrayList<>();
        for (RiskRule project : projectRules) {
            if (byId.containsKey(project.id())) {
                byId.put(project.id(), project); // override in place (preserve default position)
            } else {
                appended.add(project);
            }
        }
        List<RiskRule> merged = new ArrayList<>(byId.values());
        merged.addAll(appended);
        return List.copyOf(merged);
    }

    /** The validated {@code edgeCount("<type>")} edge types referenced by ENABLED rules (deterministic order). */
    public java.util.Set<String> referencedEdgeTypes() {
        TreeSet<String> types = new TreeSet<>();
        for (RiskRule rule : rules) {
            if (!rule.enabled()) {
                continue;
            }
            for (RiskRule.Condition c : rule.conditions()) {
                if (RiskRuleCodes.FACT_EDGE_COUNT.equals(c.fact()) && c.edgeType() != null) {
                    types.add(c.edgeType());
                }
            }
        }
        return types;
    }
}
