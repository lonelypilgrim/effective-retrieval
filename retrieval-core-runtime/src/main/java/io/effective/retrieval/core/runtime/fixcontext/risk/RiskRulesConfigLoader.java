package io.effective.retrieval.core.runtime.fixcontext.risk;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Feature 181 — the SINGLE resolver for {@code .er/risk-rules.yaml} (FR-009): BOTH the axis weights AND the
 * rules live in one project-root file. Absent/empty → the built-in defaults + 10000 bp weights, no warning.
 * Malformed/unparseable YAML → {@link ChangeRiskCodes#MALFORMED_SETTINGS} + fall back to defaults (NEVER
 * throws to the agent/CLI surface). A present file MAY add rules, retune default thresholds (by {@code id}),
 * adjust the axis weights + band cutoffs, and disable defaults by {@code id} (FR-010).
 *
 * <p>Per-element validation (reject-and-default-per-element, FR-005/011/014): unknown {@code fact} →
 * {@link RiskRuleCodes#UNKNOWN_FACT}; bad {@code op}/missing-field/>1-outcome/non-integral →
 * {@link RiskRuleCodes#INVALID_RULE}; {@code edgeCount("<type>")} with {@code !isKnownType} →
 * {@link RiskRuleCodes#UNKNOWN_EDGE_TYPE}; a project {@code reasonCode} not {@code project.<id>}-prefixed →
 * {@link RiskRuleCodes#INVALID_RULE}; an ENABLED rule referencing a {@link RiskRuleCodes#RESERVED_FACTS}
 * member → {@link RiskRuleCodes#INVALID_RULE} (currently inert — the set is empty since feature 189 made
 * {@code crossed_boundary_count} evaluable; the guard is retained for future reserved facts). A rejected
 * element is dropped; the rest of a valid set loads.
 */
public final class RiskRulesConfigLoader {

    public static final String CONFIG_DIR = ".er";
    public static final String CONFIG_FILE = "risk-rules.yaml";

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());

    /**
     * Resolve the effective {@link RiskRuleSet}. Never throws. {@code edgeRegistry} may be null (then every
     * {@code edgeCount} operand validates as unknown — conservative, FR-005); the warning sink collects the
     * CLOSED config codes surfaced on {@link RiskBlock#configWarnings()}.
     */
    public RiskRuleSet resolve(Path projectRoot, EdgeTypeRegistry edgeRegistry, Consumer<String> warningSink) {
        if (projectRoot == null) {
            return RiskRuleSet.defaults();
        }
        Path file = projectRoot.resolve(CONFIG_DIR).resolve(CONFIG_FILE);
        if (!Files.isRegularFile(file)) {
            return RiskRuleSet.defaults();
        }
        String content;
        try {
            content = Files.readString(file);
        } catch (IOException | RuntimeException ex) {
            emit(warningSink, ChangeRiskCodes.MALFORMED_SETTINGS);
            return RiskRuleSet.defaults();
        }
        if (content.isBlank()) {
            return RiskRuleSet.defaults(); // empty/whitespace-only file → defaults, no warning
        }
        Map<?, ?> yaml;
        try {
            yaml = YAML.readValue(content, Map.class);
        } catch (IOException | RuntimeException ex) {
            emit(warningSink, ChangeRiskCodes.MALFORMED_SETTINGS);
            return RiskRuleSet.defaults();
        }
        if (yaml == null || yaml.isEmpty()) {
            return RiskRuleSet.defaults(); // empty file → defaults, no warning
        }

        ChangeRiskWeights weights = parseWeights(yaml.get("weights"), warningSink);
        List<Integer> cutoffs = parseCutoffs(yaml.get("bandCutoffs"), warningSink);
        List<RiskRule> projectRules = parseRules(yaml.get("rules"), edgeRegistry, warningSink);
        List<RiskRule> merged = RiskRuleSet.merge(DefaultRiskRules.RULES, projectRules);
        return new RiskRuleSet(merged, weights, cutoffs);
    }

    // ===== weights (reuse the 153 integer-bp validation semantics) =====

    private static ChangeRiskWeights parseWeights(Object raw, Consumer<String> sink) {
        if (raw == null) {
            return ChangeRiskWeights.DEFAULT;
        }
        if (!(raw instanceof Map<?, ?> map)) {
            emit(sink, ChangeRiskCodes.MALFORMED_SETTINGS);
            return ChangeRiskWeights.DEFAULT;
        }
        int testGap = weight(map, ChangeRiskCodes.AXIS_TEST_GAP, sink);
        int blastRadius = weight(map, ChangeRiskCodes.AXIS_BLAST_RADIUS, sink);
        int dataRisk = weight(map, ChangeRiskCodes.AXIS_DATA_RISK, sink);
        int uncertainty = weight(map, ChangeRiskCodes.AXIS_UNCERTAINTY, sink);
        for (Object key : new java.util.TreeSet<>(stringKeys(map))) {
            if (!ChangeRiskCodes.AXIS_ORDER.contains(String.valueOf(key))) {
                emit(sink, ChangeRiskCodes.UNKNOWN_KEY);
            }
        }
        return new ChangeRiskWeights(testGap, blastRadius, dataRisk, uncertainty);
    }

    private static int weight(Map<?, ?> map, String axis, Consumer<String> sink) {
        Object raw = map.get(axis);
        if (raw == null) {
            return ChangeRiskWeights.DEFAULT_WEIGHT_BP;
        }
        if (!(raw instanceof Number number)) {
            emit(sink, ChangeRiskCodes.MALFORMED_SETTINGS);
            return ChangeRiskWeights.DEFAULT_WEIGHT_BP;
        }
        double value = number.doubleValue();
        if (Double.isNaN(value) || Double.isInfinite(value) || value < 0.0 || value != Math.rint(value)) {
            emit(sink, ChangeRiskCodes.MALFORMED_SETTINGS);
            return ChangeRiskWeights.DEFAULT_WEIGHT_BP;
        }
        return (int) Math.min(value, Integer.MAX_VALUE);
    }

    private static List<Integer> parseCutoffs(Object raw, Consumer<String> sink) {
        if (raw == null) {
            return RiskRuleSet.DEFAULT_BAND_CUTOFFS;
        }
        if (!(raw instanceof Map<?, ?> map)) {
            emit(sink, ChangeRiskCodes.MALFORMED_SETTINGS);
            return RiskRuleSet.DEFAULT_BAND_CUTOFFS;
        }
        int medium = cutoff(map, "medium", ChangeRiskCodes.BAND_MEDIUM_FLOOR, sink);
        int high = cutoff(map, "high", ChangeRiskCodes.BAND_HIGH_FLOOR, sink);
        return List.of(medium, high);
    }

    private static int cutoff(Map<?, ?> map, String key, int fallback, Consumer<String> sink) {
        Object raw = map.get(key);
        if (raw == null) {
            return fallback;
        }
        if (!(raw instanceof Number number) || number.doubleValue() != Math.rint(number.doubleValue())) {
            emit(sink, ChangeRiskCodes.MALFORMED_SETTINGS);
            return fallback;
        }
        return number.intValue();
    }

    // ===== rules =====

    private static List<RiskRule> parseRules(Object raw, EdgeTypeRegistry edgeRegistry, Consumer<String> sink) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            emit(sink, ChangeRiskCodes.MALFORMED_SETTINGS);
            return List.of();
        }
        List<RiskRule> out = new ArrayList<>();
        for (Object item : list) {
            RiskRule rule = parseRule(item, edgeRegistry, sink);
            if (rule != null) {
                out.add(rule);
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static RiskRule parseRule(Object item, EdgeTypeRegistry edgeRegistry, Consumer<String> sink) {
        if (!(item instanceof Map<?, ?> map)) {
            emit(sink, RiskRuleCodes.INVALID_RULE);
            return null;
        }
        String id = str(map.get("id"));
        String axis = str(map.get("axis"));
        if (id == null || id.isBlank() || axis == null || axis.isBlank()) {
            emit(sink, RiskRuleCodes.INVALID_RULE);
            return null;
        }
        boolean enabled = !(map.get("enabled") instanceof Boolean b) || b;

        // conditions
        List<RiskRule.Condition> conditions = new ArrayList<>();
        Object condRaw = map.get("conditions");
        if (condRaw != null && !(condRaw instanceof List<?>)) {
            emit(sink, RiskRuleCodes.INVALID_RULE);
            return null;
        }
        boolean referencesReserved = false;
        if (condRaw instanceof List<?> condList) {
            for (Object c : condList) {
                if (!(c instanceof Map<?, ?> cm)) {
                    emit(sink, RiskRuleCodes.INVALID_RULE);
                    return null;
                }
                String factRaw = str(cm.get("fact"));
                RiskRule.Op op = RiskRule.Op.fromToken(str(cm.get("op")));
                Object operand = cm.get("operand");
                if (factRaw == null || op == null || operand == null) {
                    emit(sink, RiskRuleCodes.INVALID_RULE);
                    return null;
                }
                String fact = factRaw;
                String edgeType = null;
                String parsedEdgeType = parseEdgeCount(factRaw);
                if (parsedEdgeType != null) {
                    fact = RiskRuleCodes.FACT_EDGE_COUNT;
                    edgeType = parsedEdgeType;
                }
                if (!RiskRuleCodes.FACT_NAMES.contains(fact)) {
                    emit(sink, RiskRuleCodes.UNKNOWN_FACT);
                    return null;
                }
                if (RiskRuleCodes.FACT_EDGE_COUNT.equals(fact)) {
                    if (edgeType == null || edgeRegistry == null || !edgeRegistry.isKnownType(edgeType)) {
                        emit(sink, RiskRuleCodes.UNKNOWN_EDGE_TYPE);
                        return null;
                    }
                }
                if (RiskRuleCodes.RESERVED_FACTS.contains(fact)) {
                    referencesReserved = true;
                }
                if (!(operand instanceof Number || operand instanceof Boolean)) {
                    emit(sink, RiskRuleCodes.INVALID_RULE);
                    return null;
                }
                if (operand instanceof Number n && n.doubleValue() != Math.rint(n.doubleValue())) {
                    emit(sink, RiskRuleCodes.INVALID_RULE);
                    return null;
                }
                conditions.add(new RiskRule.Condition(fact, edgeType, op,
                        operand instanceof Boolean ? operand : ((Number) operand).intValue()));
            }
        }
        // An ENABLED rule referencing a reserved fact is rejected; a disabled one loads as a slot. Currently
        // INERT (RESERVED_FACTS is empty since feature 189) — retained for future reserved facts.
        if (enabled && referencesReserved) {
            emit(sink, RiskRuleCodes.INVALID_RULE);
            return null;
        }

        // outcome — exactly one of score | bucket | scoreDelta
        RiskRule.Outcome outcome = parseOutcome(map, sink);
        if (outcome == null) {
            return null; // diagnostic already emitted
        }

        // reasonCode — project rules MUST be project.<id>-prefixed (FR-010)
        String reasonCode = str(map.get("reasonCode"));
        boolean isProjectRule = !isDefaultId(id);
        if (reasonCode != null && !reasonCode.isBlank() && isProjectRule
                && !reasonCode.startsWith(RiskRuleCodes.PROJECT_PREFIX)) {
            emit(sink, RiskRuleCodes.INVALID_RULE);
            return null;
        }

        List<String> missing = parseMissing(map.get("missingEvidence"));
        return new RiskRule(id, axis, conditions, outcome, reasonCode, missing, enabled);
    }

    private static RiskRule.Outcome parseOutcome(Map<?, ?> map, Consumer<String> sink) {
        boolean hasScore = map.containsKey("score");
        boolean hasBucket = map.containsKey("bucket");
        boolean hasDelta = map.containsKey("scoreDelta");
        int count = (hasScore ? 1 : 0) + (hasBucket ? 1 : 0) + (hasDelta ? 1 : 0);
        if (count != 1) {
            emit(sink, RiskRuleCodes.INVALID_RULE);
            return null;
        }
        if (hasScore) {
            Integer v = integral(map.get("score"));
            if (v == null) {
                emit(sink, RiskRuleCodes.INVALID_RULE);
                return null;
            }
            return new RiskRule.Score(v);
        }
        if (hasDelta) {
            Integer v = integral(map.get("scoreDelta"));
            if (v == null) {
                emit(sink, RiskRuleCodes.INVALID_RULE);
                return null;
            }
            return new RiskRule.ScoreDelta(v);
        }
        // bucket
        if (!(map.get("bucket") instanceof Map<?, ?> bm)) {
            emit(sink, RiskRuleCodes.INVALID_RULE);
            return null;
        }
        String fact = str(bm.get("fact"));
        if (fact == null || !RiskRuleCodes.FACT_NAMES.contains(fact)) {
            emit(sink, fact == null ? RiskRuleCodes.INVALID_RULE : RiskRuleCodes.UNKNOWN_FACT);
            return null;
        }
        if (!(bm.get("steps") instanceof List<?> steps) || steps.isEmpty()) {
            emit(sink, RiskRuleCodes.INVALID_RULE);
            return null;
        }
        List<RiskRule.Step> parsed = new ArrayList<>();
        for (Object s : steps) {
            if (!(s instanceof Map<?, ?> sm)) {
                emit(sink, RiskRuleCodes.INVALID_RULE);
                return null;
            }
            Integer ge = integral(sm.get("ge"));
            Integer sc = integral(sm.get("score"));
            if (ge == null || sc == null) {
                emit(sink, RiskRuleCodes.INVALID_RULE);
                return null;
            }
            parsed.add(new RiskRule.Step(ge, sc));
        }
        return new RiskRule.Bucket(fact, parsed);
    }

    private static List<String> parseMissing(Object raw) {
        if (raw == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                String s = str(item);
                if (s != null && !s.isBlank()) {
                    out.add(s);
                }
            }
        } else {
            String s = str(raw);
            if (s != null && !s.isBlank()) {
                out.add(s);
            }
        }
        return out;
    }

    private static boolean isDefaultId(String id) {
        for (RiskRule rule : DefaultRiskRules.RULES) {
            if (rule.id().equals(id)) {
                return true;
            }
        }
        return false;
    }

    /** Parse {@code edgeCount("x")} / {@code edgeCount('x')} → {@code x}; null if not the edgeCount form. */
    private static String parseEdgeCount(String fact) {
        String f = fact.trim();
        if (!f.startsWith(RiskRuleCodes.FACT_EDGE_COUNT + "(") || !f.endsWith(")")) {
            return null;
        }
        String inner = f.substring((RiskRuleCodes.FACT_EDGE_COUNT + "(").length(), f.length() - 1).trim();
        if ((inner.startsWith("\"") && inner.endsWith("\"")) || (inner.startsWith("'") && inner.endsWith("'"))) {
            inner = inner.substring(1, inner.length() - 1);
        }
        return inner;
    }

    private static Integer integral(Object value) {
        if (value instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue())) {
            return n.intValue();
        }
        return null;
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static List<String> stringKeys(Map<?, ?> map) {
        List<String> keys = new ArrayList<>();
        for (Object key : map.keySet()) {
            keys.add(String.valueOf(key));
        }
        return keys;
    }

    private static void emit(Consumer<String> sink, String code) {
        if (sink != null) {
            sink.accept(code);
        }
    }
}
