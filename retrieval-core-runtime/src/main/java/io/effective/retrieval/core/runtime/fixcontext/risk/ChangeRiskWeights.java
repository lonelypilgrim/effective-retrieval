package io.effective.retrieval.core.runtime.fixcontext.risk;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Feature 153 — the per-axis weights for the change-risk aggregation (gate-2 C-1/C-2: max-of-weighted-axes).
 * Each weight is an integer in BASIS POINTS (10000 == 1.0×); the per-axis weighted score is
 * {@code min(100, axisScore × weight_bp / 10000)} (integer arithmetic — NO floats, the 153 non-determinism
 * trap). There is NO sum-to-1 constraint (one weight may be bumped without rebalancing the rest).
 *
 * <p>{@link #DEFAULT} (10000 each) makes the block work with ZERO config. {@link #fromProfile} loads an
 * optional {@code pluginSettings.changeRisk.weights} override at query time, validating each weight as a
 * {@code Number >= 0} (rejecting negative/NaN/non-number and unknown keys); rejected input falls back to the
 * DEFAULT for THAT value and appends a CLOSED {@code configWarnings} code
 * ({@link ChangeRiskCodes#MALFORMED_SETTINGS} / {@link ChangeRiskCodes#UNKNOWN_KEY}) to the sink. Warnings are
 * appended in a deterministic order (the fixed axis order, then unknown keys sorted).
 */
public record ChangeRiskWeights(
        int testGap,
        int blastRadius,
        int dataRisk,
        int uncertainty
) {

    /** 1.0× per axis (weighted == raw); the zero-config default. */
    public static final int DEFAULT_WEIGHT_BP = 10000;

    public static final ChangeRiskWeights DEFAULT =
            new ChangeRiskWeights(DEFAULT_WEIGHT_BP, DEFAULT_WEIGHT_BP, DEFAULT_WEIGHT_BP, DEFAULT_WEIGHT_BP);

    static final String SETTINGS_KEY = "changeRisk";
    static final String WEIGHTS_KEY = "weights";

    /** Weight for the named axis (one of {@link ChangeRiskCodes#AXIS_ORDER}). */
    public int forAxis(String axis) {
        return switch (axis) {
            case ChangeRiskCodes.AXIS_TEST_GAP -> testGap;
            case ChangeRiskCodes.AXIS_BLAST_RADIUS -> blastRadius;
            case ChangeRiskCodes.AXIS_DATA_RISK -> dataRisk;
            case ChangeRiskCodes.AXIS_UNCERTAINTY -> uncertainty;
            default -> DEFAULT_WEIGHT_BP;
        };
    }

    /** The echoed EFFECTIVE weights as an ordered map (axis order), for {@link RiskBlock#weights()}. */
    public Map<String, Integer> asMap() {
        Map<String, Integer> out = new LinkedHashMap<>();
        out.put(ChangeRiskCodes.AXIS_TEST_GAP, testGap);
        out.put(ChangeRiskCodes.AXIS_BLAST_RADIUS, blastRadius);
        out.put(ChangeRiskCodes.AXIS_DATA_RISK, dataRisk);
        out.put(ChangeRiskCodes.AXIS_UNCERTAINTY, uncertainty);
        return out;
    }

    /**
     * Load the {@code pluginSettings.changeRisk.weights} override. Absent profile/block → {@link #DEFAULT} +
     * empty sink. A malformed value (non-number, negative, NaN) → DEFAULT for that axis + a
     * {@link ChangeRiskCodes#MALFORMED_SETTINGS} code. An unknown key under {@code weights} →
     * {@link ChangeRiskCodes#UNKNOWN_KEY}. Deterministic: known axes validated in {@link ChangeRiskCodes#AXIS_ORDER},
     * unknown keys then appended in sorted order.
     *
     * @param pluginSettings the {@code pluginSettings} map (may be null/empty)
     * @param warningSink    appends CLOSED configWarnings codes (may be null to discard)
     */
    public static ChangeRiskWeights fromProfile(Map<String, Object> pluginSettings, Consumer<String> warningSink) {
        if (pluginSettings == null || pluginSettings.isEmpty()) {
            return DEFAULT;
        }
        Object changeRiskRaw = pluginSettings.get(SETTINGS_KEY);
        if (changeRiskRaw == null) {
            return DEFAULT;
        }
        if (!(changeRiskRaw instanceof Map<?, ?> changeRiskMap)) {
            emit(warningSink, ChangeRiskCodes.MALFORMED_SETTINGS);
            return DEFAULT;
        }
        Object weightsRaw = changeRiskMap.get(WEIGHTS_KEY);
        if (weightsRaw == null) {
            return DEFAULT;
        }
        if (!(weightsRaw instanceof Map<?, ?> weightsMap)) {
            emit(warningSink, ChangeRiskCodes.MALFORMED_SETTINGS);
            return DEFAULT;
        }
        int testGap = weight(weightsMap, ChangeRiskCodes.AXIS_TEST_GAP, warningSink);
        int blastRadius = weight(weightsMap, ChangeRiskCodes.AXIS_BLAST_RADIUS, warningSink);
        int dataRisk = weight(weightsMap, ChangeRiskCodes.AXIS_DATA_RISK, warningSink);
        int uncertainty = weight(weightsMap, ChangeRiskCodes.AXIS_UNCERTAINTY, warningSink);
        // Unknown keys (anything not a known axis) → one UNKNOWN_KEY per offending key, sorted deterministically.
        new java.util.TreeSet<>(stringKeys(weightsMap)).forEach(key -> {
            if (!ChangeRiskCodes.AXIS_ORDER.contains(key)) {
                emit(warningSink, ChangeRiskCodes.UNKNOWN_KEY);
            }
        });
        return new ChangeRiskWeights(testGap, blastRadius, dataRisk, uncertainty);
    }

    private static int weight(Map<?, ?> weightsMap, String axis, Consumer<String> sink) {
        Object raw = weightsMap.get(axis);
        if (raw == null) {
            return DEFAULT_WEIGHT_BP;
        }
        if (!(raw instanceof Number number)) {
            emit(sink, ChangeRiskCodes.MALFORMED_SETTINGS);
            return DEFAULT_WEIGHT_BP;
        }
        double value = number.doubleValue();
        if (Double.isNaN(value) || Double.isInfinite(value) || value < 0.0) {
            emit(sink, ChangeRiskCodes.MALFORMED_SETTINGS);
            return DEFAULT_WEIGHT_BP;
        }
        // Integer basis points: a YAML weight is an integer bp value (e.g. 3000 = 0.3×). A fractional /
        // non-integral Number (e.g. 0.5) cannot be expressed in bp without silent truncation to 0, so it is
        // treated as MALFORMED → DEFAULT for that axis + a configWarnings code (honesty: never silently 0).
        if (value != Math.rint(value)) {
            emit(sink, ChangeRiskCodes.MALFORMED_SETTINGS);
            return DEFAULT_WEIGHT_BP;
        }
        return (int) Math.min(value, Integer.MAX_VALUE);
    }

    private static List<String> stringKeys(Map<?, ?> map) {
        List<String> keys = new java.util.ArrayList<>();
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
