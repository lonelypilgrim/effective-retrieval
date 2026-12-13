package io.effective.retrieval.core.runtime.fixcontext.packing;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Feature 156 — the query-time packing weights, mirroring {@code ChangeRiskWeights.fromProfile} (153 mould):
 * a {@code roleWeights} table (architectural-role STRING → integer basis points, default-neutral 10000 for
 * absent/{@code role.unknown}) and a {@code confidence} basis-point mapping (FR-004: EXACT/MANUAL=10000,
 * INFERRED=6000, HEURISTIC=3000, unknown→3000). All values are integer bp; the banned fractional
 * confidence-weight accessor is NEVER referenced (M-4). Overrides are validated per value: non-Number / negative /
 * NaN / Infinite / fractional-non-integral → DEFAULT-for-that-value + a CLOSED
 * {@link PackingCodes#MALFORMED_SETTINGS}; an unknown top-level key → {@link PackingCodes#UNKNOWN_KEY}.
 * A role weight above {@link #MAX_ROLE_BP} is silently clamped (the FR-003 overflow bound). Warnings are
 * appended in a deterministic order (the fixed known-key order, then unknown keys sorted).
 *
 * <p>{@link #DEFAULT} (empty override maps) makes the scorer work with ZERO config (neutral role + FR-004
 * confidence). The {@code roleWeights}/{@code confidence} maps hold ONLY the explicit overrides, so DEFAULT
 * compares {@code equals} to any load that produced no accepted override (the unknown-key / fully-malformed
 * cases).
 */
public record PackingWeights(
        Map<String, Integer> roleWeights,
        Map<String, Integer> confidence
) {

    /** 1.0× neutral — the default for an absent role weight (FR-005). */
    public static final int DEFAULT_ROLE_BP = 10000;

    /** The documented role-weight cap (FR-003 overflow bound). */
    public static final int MAX_ROLE_BP = 100000;

    // ===== FR-004 PINNED confidence basis points (ordering-only, monotone with confidenceRank) =====
    public static final int CONF_EXACT_BP = 10000;
    public static final int CONF_INFERRED_BP = 6000;
    public static final int CONF_HEURISTIC_BP = 3000;

    /** The empty-override default (neutral role + FR-004 confidence). */
    public static final PackingWeights DEFAULT = new PackingWeights(Map.of(), Map.of());

    public PackingWeights {
        roleWeights = roleWeights == null ? Map.of() : Map.copyOf(roleWeights);
        confidence = confidence == null ? Map.of() : Map.copyOf(confidence);
    }

    /** The role basis points for {@code role} — an explicit override, else the neutral default. */
    public int roleBp(String role) {
        if (role == null) {
            return DEFAULT_ROLE_BP;
        }
        return roleWeights.getOrDefault(role, DEFAULT_ROLE_BP);
    }

    /** The confidence basis points for {@code band} — an explicit override, else the FR-004 default. */
    public int confBp(String band) {
        Integer override = band == null ? null : confidence.get(band);
        if (override != null) {
            return override;
        }
        return defaultConfBp(band);
    }

    private static int defaultConfBp(String band) {
        if (band == null) {
            return CONF_HEURISTIC_BP;
        }
        return switch (band) {
            case "EXACT", "MANUAL" -> CONF_EXACT_BP;
            case "INFERRED" -> CONF_INFERRED_BP;
            default -> CONF_HEURISTIC_BP; // HEURISTIC / unknown → the lowest weight
        };
    }

    /** The echoed EFFECTIVE override table (role weights then confidence overrides), for the evidence block. */
    public Map<String, Integer> asMap() {
        Map<String, Integer> out = new LinkedHashMap<>();
        out.putAll(new TreeMap<>(roleWeights));
        out.putAll(new TreeMap<>(confidence));
        return out;
    }

    /**
     * Load the {@code pluginSettings.packing} override. Absent profile/block → {@link #DEFAULT} + empty sink.
     * Deterministic: the known keys ({@code roleWeights}, then {@code confidence}) are validated in
     * {@link PackingCodes#KNOWN_KEYS} order, then unknown keys are appended in sorted order.
     */
    public static PackingWeights fromProfile(Map<String, Object> pluginSettings, Consumer<String> warningSink) {
        if (pluginSettings == null || pluginSettings.isEmpty()) {
            return DEFAULT;
        }
        Object packingRaw = pluginSettings.get(PackingCodes.SETTINGS_KEY);
        if (packingRaw == null) {
            return DEFAULT;
        }
        if (!(packingRaw instanceof Map<?, ?> packingMap)) {
            emit(warningSink, PackingCodes.MALFORMED_SETTINGS);
            return DEFAULT;
        }
        Map<String, Integer> roleWeights = subTable(packingMap, PackingCodes.ROLE_WEIGHTS_KEY, MAX_ROLE_BP, warningSink);
        // Symmetric with roleWeights: clamp confidence bp to the same MAX_ROLE_BP per-factor cap (the FR-003
        // overflow bound is derived from both factors ≤ MAX_ROLE_BP). Overflow is already proven safe at the
        // maxima; this removes the asymmetry where a confidence override alone could exceed the documented cap.
        Map<String, Integer> confidence = subTable(packingMap, PackingCodes.CONFIDENCE_KEY, MAX_ROLE_BP, warningSink);
        new TreeSet<>(stringKeys(packingMap)).forEach(key -> {
            if (!PackingCodes.KNOWN_KEYS.contains(key)) {
                emit(warningSink, PackingCodes.UNKNOWN_KEY);
            }
        });
        return new PackingWeights(roleWeights, confidence);
    }

    /** Read + validate one sub-table ({@code roleWeights} / {@code confidence}). Malformed shape → empty + code. */
    private static Map<String, Integer> subTable(Map<?, ?> packingMap, String key, int maxBp, Consumer<String> sink) {
        Object raw = packingMap.get(key);
        if (raw == null) {
            return Map.of();
        }
        if (!(raw instanceof Map<?, ?> table)) {
            emit(sink, PackingCodes.MALFORMED_SETTINGS);
            return Map.of();
        }
        // Validate entries in a deterministic (sorted-key) order so warnings are stable.
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String entryKey : new TreeSet<>(stringKeys(table))) {
            Integer value = validate(table.get(entryKey), maxBp, sink);
            if (value != null) {
                out.put(entryKey, value);
            }
        }
        return out;
    }

    /** A bp value MUST be a Number, finite, non-negative, integral. Above-max is silently clamped (FR-003). */
    private static Integer validate(Object raw, int maxBp, Consumer<String> sink) {
        if (!(raw instanceof Number number)) {
            emit(sink, PackingCodes.MALFORMED_SETTINGS);
            return null;
        }
        double value = number.doubleValue();
        if (Double.isNaN(value) || Double.isInfinite(value) || value < 0.0 || value != Math.rint(value)) {
            emit(sink, PackingCodes.MALFORMED_SETTINGS);
            return null;
        }
        long asLong = (long) value;
        return (int) Math.min(asLong, maxBp);
    }

    private static java.util.List<String> stringKeys(Map<?, ?> map) {
        java.util.List<String> keys = new java.util.ArrayList<>();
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
